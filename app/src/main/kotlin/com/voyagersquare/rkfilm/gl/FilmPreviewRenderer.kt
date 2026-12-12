package com.voyagersquare.rkfilm.gl

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import com.voyagersquare.rkfilm.core.CubeLut
import com.voyagersquare.rkfilm.core.FilmProcessor
import com.voyagersquare.rkfilm.core.FilmProfile
import com.voyagersquare.rkfilm.core.FilmType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Prikaz kamere uživo s primijenjenim filmom (LUT + vinjeta + zrno) na GPU-u.
 * Halacija i mekoća se u pregledu ne prikazuju – primjenjuju se na snimljenu fotografiju.
 */
class FilmPreviewRenderer(private val view: GLSurfaceView) :
    GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    private class Input(
        val texId: Int,
        val st: SurfaceTexture,
        val surface: Surface,
        val width: Int,
        val height: Int,
        val generation: Int,
    )

    private val glExecutor = Executor { r -> view.queueEvent(r) }
    private val main = Handler(Looper.getMainLooper())

    private var current: Input? = null
    private var pendingRequest: SurfaceRequest? = null
    private var generation = 0
    private var glReady = false

    private var program = 0
    private var lutTex = 0
    private var lutSize = 2
    private var lut: CubeLut? = null
    @Volatile private var lutDirty = false
    @Volatile private var profile: FilmProfile? = null
    @Volatile private var grainStrength = 1f
    @Volatile private var rotationDegrees = 90

    private val texMatrix = FloatArray(16)
    private var viewW = 1
    private var viewH = 1
    private var frame = 0

    /** Poziva se (na glavnoj niti) kad se GL kontekst ponovno stvori – kamera treba novu površinu. */
    var onContextRecreated: (() -> Unit)? = null

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        ))
        position(0)
    }

    val surfaceProvider = Preview.SurfaceProvider { request -> view.queueEvent { handleRequest(request) } }

    fun setFilm(profile: FilmProfile, lut: CubeLut, grainStrength: Float) {
        view.queueEvent {
            this.profile = profile
            this.grainStrength = grainStrength
            if (this.lut !== lut) {
                this.lut = lut
                lutDirty = true
            }
            view.requestRender()
        }
    }

    // ------------------------------------------------------------------ površina kamere

    private fun handleRequest(request: SurfaceRequest) {
        if (!glReady) {
            pendingRequest?.willNotProvideSurface()
            pendingRequest = request
            return
        }
        val tex = createOesTexture()
        val st = SurfaceTexture(tex)
        st.setDefaultBufferSize(request.resolution.width, request.resolution.height)
        st.setOnFrameAvailableListener(this)
        val surface = Surface(st)
        val input = Input(tex, st, surface, request.resolution.width, request.resolution.height, generation)
        request.setTransformationInfoListener(glExecutor) { info ->
            rotationDegrees = info.rotationDegrees
        }
        request.provideSurface(surface, glExecutor) { release(input) }
        current = input
    }

    private fun release(input: Input) {
        try {
            input.surface.release()
            input.st.release()
        } catch (t: Throwable) {
            Log.w(TAG, "release", t)
        }
        if (input.generation == generation && glReady) {
            GLES30.glDeleteTextures(1, intArrayOf(input.texId), 0)
        }
        if (current === input) current = null
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        view.requestRender()
    }

    // ------------------------------------------------------------------ GL

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        generation++
        program = buildProgram(VERTEX, FRAGMENT)
        lutTex = 0
        lutDirty = lut != null
        glReady = true

        val stale = current
        if (stale != null && stale.generation != generation) {
            // Stari SurfaceTexture pripada uništenom kontekstu: zatraži novu površinu od kamere.
            current = null
            main.post { onContextRecreated?.invoke() }
        }
        pendingRequest?.let {
            pendingRequest = null
            handleRequest(it)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width
        viewH = height
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (lutDirty) uploadLut()
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val input = current ?: return
        try {
            input.st.updateTexImage()
            input.st.getTransformMatrix(texMatrix)
        } catch (t: Throwable) {
            return
        }
        val p = profile ?: return
        if (lutTex == 0) return

        // Ispuni prikaz (centralno izrezivanje), uzimajući u obzir rotaciju senzora.
        val swap = rotationDegrees % 180 != 0
        val cw = (if (swap) input.height else input.width).toFloat()
        val ch = (if (swap) input.width else input.height).toFloat()
        val contentAspect = cw / ch
        val viewAspect = viewW.toFloat() / viewH
        val sx: Float
        val sy: Float
        if (contentAspect > viewAspect) {
            sx = contentAspect / viewAspect; sy = 1f
        } else {
            sx = 1f; sy = viewAspect / contentAspect
        }

        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, input.texId)
        GLES30.glUniform1i(loc("uCam"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
        GLES30.glUniform1i(loc("uLut"), 1)
        GLES30.glUniform1f(loc("uLutSize"), lutSize.toFloat())
        GLES30.glUniformMatrix4fv(loc("uTexMatrix"), 1, false, texMatrix, 0)
        GLES30.glUniform2f(loc("uScale"), sx, sy)
        GLES30.glUniform2f(loc("uVignette"), p.vignette.amount, p.vignette.softness)
        val g = p.grain
        val grainPx = maxOf(1f, g.size * viewH / 3000f)
        GLES30.glUniform4f(loc("uGrain"), g.amount * grainStrength * FilmProcessor.GRAIN_SCALE, grainPx,
            if (p.type == FilmType.BW) 0f else g.chroma, 0f)
        GLES30.glUniform3f(loc("uGrainZones"), g.shadows, g.midtones, g.highlights)
        frame = (frame + 1) % 997
        GLES30.glUniform1f(loc("uSeed"), frame.toFloat())

        val aPos = GLES30.glGetAttribLocation(program, "aPos")
        val aTex = GLES30.glGetAttribLocation(program, "aTex")
        quad.position(0)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 16, quad)
        GLES30.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES30.glVertexAttribPointer(aTex, 2, GLES30.GL_FLOAT, false, 16, quad)
        GLES30.glEnableVertexAttribArray(aTex)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun loc(name: String) = GLES30.glGetUniformLocation(program, name)

    private fun uploadLut() {
        val l = lut ?: return
        lutDirty = false
        if (lutTex == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            lutTex = ids[0]
        }
        val bytes = l.toRgba8()
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes).position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8, l.size, l.size, l.size, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        lutSize = l.size
    }

    private fun createOesTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES30.glGetShaderInfoLog(s)
                GLES30.glDeleteShader(s)
                throw RuntimeException("Shader compile failed: $log")
            }
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Program link failed: " + GLES30.glGetProgramInfoLog(p))
        return p
    }

    companion object {
        private const val TAG = "FilmPreview"

        private const val VERTEX = """#version 300 es
in vec2 aPos;
in vec2 aTex;
uniform mat4 uTexMatrix;
uniform vec2 uScale;
out vec2 vTex;
out vec2 vUv;
void main() {
    gl_Position = vec4(aPos * uScale, 0.0, 1.0);
    vTex = (uTexMatrix * vec4(aTex, 0.0, 1.0)).xy;
    vUv = aTex;
}
"""

        private const val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
precision highp sampler3D;
uniform samplerExternalOES uCam;
uniform sampler3D uLut;
uniform float uLutSize;
uniform vec2 uVignette;   // amount, softness
uniform vec4 uGrain;      // strength, size(px), chroma, -
uniform vec3 uGrainZones; // shadows, midtones, highlights
uniform float uSeed;
in vec2 vTex;
in vec2 vUv;
out vec4 fragColor;

float hash(vec3 p) {
    p = fract(p * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.x + p.y) * p.z);
}
float gnoise(vec2 cell, float c) {
    // približno N(0,1): zbroj 4 uniformne
    float s = hash(vec3(cell, uSeed + c)) + hash(vec3(cell + 17.0, uSeed + c))
            + hash(vec3(cell + 41.0, uSeed + c)) + hash(vec3(cell + 73.0, uSeed + c));
    return (s - 2.0) * 1.7320508;
}

void main() {
    vec3 c = texture(uCam, vTex).rgb;

    // vinjeta
    vec2 d = (vUv - 0.5) * 2.0;
    float r = length(d) * 0.70710678;
    float inner = 1.0 - clamp(uVignette.y, 0.01, 1.0);
    float t = clamp((r - inner) / max(1.0 - inner, 0.001), 0.0, 1.0);
    float f = 1.0 - uVignette.x * t * t * (3.0 - 2.0 * t);
    c *= pow(f, 0.4545);

    // LUT filma
    vec3 coord = clamp(c, 0.0, 1.0) * ((uLutSize - 1.0) / uLutSize) + 0.5 / uLutSize;
    c = texture(uLut, coord).rgb;

    // zrno
    if (uGrain.x > 0.0) {
        float lum = dot(c, vec3(0.2126, 0.7152, 0.0722));
        float inv = 1.0 - lum;
        float w = uGrainZones.x * inv * inv + uGrainZones.y * 2.0 * lum * inv + uGrainZones.z * lum * lum;
        vec2 cell = floor(gl_FragCoord.xy / uGrain.y);
        float a = uGrain.x * w;
        float n = gnoise(cell, 0.0);
        c += a * n;
        if (uGrain.z > 0.0) {
            float n1 = gnoise(cell, 5.0) * uGrain.z * a;
            float n2 = gnoise(cell, 9.0) * uGrain.z * a;
            c += vec3(n1, -0.5 * n1 - 0.3 * n2, n2);
        }
    }
    fragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""
    }
}
