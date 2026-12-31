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

### Seria (półautomat, od 1.4.0)

- **Seria** na górze → lista ofert z panelu (🟢 aktywna, ⚪ wygasła, ⏸ wstrzymana) → zaznaczasz kilka
  („Zaznacz wygasłe” robi to jednym kliknięciem) → **Start**.
- Aplikacja po kolei otwiera czysty link oferty (bez parametrów) i podświetla **Udostępnij**. Ty klikasz
  „Udostępnij” → „Kopiuj link”, a aplikacja sama zapisuje nowy link Allegro Share w panelu (oferta liczy
  czas od nowa) i po kilku sekundach (Ustawienia: 3/5/8/12 s) otwiera następną.
- Nie widać **Udostępnij** albo (w „klikaj sam”) okna z **Kopiuj link** → aplikacja czeka 5 s i raz odświeża stronę (raz na ofertę).
  Dopiero gdy przycisku dalej nie ma, prosi o pomoc.
- Oferta zakończona albo przekierowana → pasek nad stroną pyta: **Wybierz inną** (wyszukiwanie po tytule; skopiowany
  link nowej oferty zastępuje wygasłą – z nowym tytułem, ceną i zdjęciem) albo **Dalej**. Przycisk
  **Wygasła** oznacza ofertę ręcznie.
- Przy wygasłej ofercie można też od razu otworzyć inną ofertę (także stronę produktu) i skopiować jej link:
  aplikacja pokazuje tytuł i cenę i pyta, czy wstawić ją do banera. O skopiowany, a niezapisany link pyta też po „Dalej”.
- **Seria: klikaj sam** (Ustawienia, od 1.5.0, domyślnie wyłączone): aplikacja sama klika „Udostępnij”
  i „Kopiuj link” (po `data-analytics-interaction-label`: `shareOffer`, `ModalShare_CopyClick`). Działa tylko,
  gdy jest na ekranie. Staje z sygnałem przy wygasłej ofercie, braku przycisku, logowaniu lub captchy.
- Serwer: `GET /api/app/oferty`, `POST /api/app/odnow/<id>` (sesja panelu + nagłówek `X-Csrf`).

### Tryb nauki (Ustawienia)

- Wyłączony domyślnie. Gdy włączony, zapisuje na telefonie kliknięcia na stronach allegro.pl w karcie Allegro:
  opis elementu i 4 przodków (tag, klasy, napis, aria-label, data-*), ramkę, kod SVG ikonki i mały wycinek
  ekranu (PNG), plus przebieg serii (stan oferty, czy znaleziono „Udostępnij”, wynik zapisu).
- Pomija pola formularzy, strony logowania, płatności i ustawień konta. Maks. 6 MB.
- **Wyślij logi** → `POST /api/app/logi` → plik w `~/Desktop/allegro/logi-apki/` na serwerze (40 ostatnich
  na konto). Po wysłaniu logi znikają z telefonu. Służą do nauczenia aplikacji pełnego automatu.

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
