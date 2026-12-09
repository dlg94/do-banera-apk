# Do banera – Android

Aplikacja na Androida do [Baner Allegro Share](https://api-allegro.d4g.pl/start): przeglądasz Allegro,
kopiujesz link Allegro Share i jednym kliknięciem dodajesz ofertę do swojego banera.

## Jak działa

- **Dwie karty:** *Allegro* (przeglądarka) i *Panel* (`api-allegro.d4g.pl/admin`). Logujesz się do panelu raz,
  sesja zostaje zapamiętana.
- **Kopiujesz link** („Udostępnij” → „Kopiuj”) w karcie Allegro → aplikacja pyta „Dodać do banera?”.
- **Z aplikacji Allegro:** „Udostępnij” → wybierz **Do banera**. Albo skopiuj link i wróć do aplikacji – sama
  zauważy link w schowku.
- Po „Dodaj” aplikacja otwiera ofertę, uruchamia zakładkę **➕ Do banera** z panelu (podaje jej link
  automatycznie) i przechodzi do panelu z uzupełnionym tytułem, ceną i zdjęciem. Sprawdzasz i klikasz
  **Dodaj ofertę**.
- Jeśli zakładki jeszcze nie ma (przed pierwszym otwarciem panelu po zalogowaniu), aplikacja sama odczytuje
  dane z oferty i wypełnia formularz.
- Karta **Share** otwiera Moje Allegro → Allegro Share.
- Przycisk **➕ Baner** na górze: bierze link ze schowka albo prosi o wklejenie.

## Pobieranie

Najnowsza wersja: **[DoBanera.apk](https://github.com/dlg94/do-banera-apk/releases/latest/download/DoBanera.apk)**
(zakładka **Releases**). Link jest też na stronie https://api-allegro.d4g.pl/start.

## Aktualizacje

Aplikacja co 12 h (przy uruchomieniu) sprawdza najnowsze wydanie w Releases. Gdy jest nowsze, pokazuje okienko
„Nowa wersja aplikacji” z opisem zmian i przyciskiem **Pobierz**. Ręcznie: **Ustawienia → Sprawdź aktualizacje**.
Nowa wersja = nowy tag `v*` (patrz niżej) – numer z tagu porównywany jest z wersją zainstalowanej aplikacji.

## Budowanie

- Każdy push do `main` buduje APK (artefakt w Actions).
- Tag `v*` (np. `git tag v1.0.1 && git push --tags`) tworzy Release.
- Podpis: sekrety `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Klucz leży poza repo
  (`Desktop/do-banera-apk-klucz`) – nie zgub go, bez niego nie zainstalujesz aktualizacji na istniejącą
  aplikację.

Lokalnie (Java z Android Studio):

```
set JAVA_HOME=C:\Program Files\Android\Android Studio\jbr
gradlew assembleRelease
```
