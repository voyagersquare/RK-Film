# RK Film

Android kamera koja emulira analogne filmove (crno-bijele i u boji).
Sučelje je po uzoru na Pro način sistemske kamere: zum, EV, brzina zatvarača (S), ISO, balans bijele (WB) i fokus (AF), uz traku za odabir filma.

## Instalacija na mobitel

1. Otvori **Releases → `najnovije`** u ovom repozitoriju (na mobitelu, u pregledniku).
2. Preuzmi `RK-Film-<broj>.apk` i otvori ga.
3. Kad Android pita, dopusti instalaciju iz tog izvora.
   Na HyperOS-u treba potvrditi i sigurnosno upozorenje.

Svaka nova verzija instalira se preko stare, bez brisanja aplikacije.
APK se izgradi automatski pri svakom pushu (GitHub Actions → *Izgradnja APK-a*).

## Kako radi

| Dio | Gdje | Što radi |
|---|---|---|
| Boje i tonovi filma | `app/src/main/assets/films/<film>/lut.cube` | 3D LUT: tonska krivulja, kontrast, boje / C-B pretvorba |
| Parametri filma | `.../<film>/profile.json` | zrno, halacija, vinjeta, mekoća + sekcija `look` iz koje nastaje LUT |
| Obrada fotografije | `filmcore/` (Kotlin) | primjenjuje film u punoj rezoluciji (isti kod u aplikaciji i na računalu) |
| Pregled uživo | `app/.../gl/FilmPreviewRenderer.kt` | LUT, vinjeta i zrno na GPU-u (halacija i mekoća vide se tek na fotografiji) |
| Analiza uzoraka | `tools/filmlab/analyze.py` | iz skenova filma mjeri kontrast, crne/bijele, obojenje, zrno i vinjetu |

Fotografije se spremaju u **Galerija → Pictures/RK Film**.
Gumb s tri kruga (desno od zuma) uvozi postojeću fotografiju i primjenjuje odabrani film.

## Novi film

1. Stavi skenove filma u `samples/<id_filma>/` (originalne skenove, ne smanjene i ne jako komprimirane, jer se inače izgubi zrno).
2. Pokreni analizu:
   ```bash
   python3 tools/filmlab/analyze.py samples/<id_filma> --id <id_filma> --name "Naziv" --iso 400 --write
   ```
3. Doradi `profile.json` (sekcija `look`), pa generiraj LUT:
   ```bash
   python3 tools/filmlab/build_luts.py <id_filma>
   ```
4. Provjeri rezultat na računalu, istim kodom kao u aplikaciji:
   ```bash
   ./gradlew :filmcli:run --args="app/src/main/assets/films/<id_filma> ulaz.jpg izlaz.jpg"
   ```

## Filmovi

| Film | Vrsta | Izvor |
|---|---|---|
| Potsdam Kino 100 | C/B | analiza uzoraka + ORWO UN54 datasheet |
| Topli negativ 400 | boja | generički izgled (nije analiziran) |
| Kino 500T | boja | generički izgled (nije analiziran) |
| Dijapozitiv 100 | boja | generički izgled (nije analiziran) |
