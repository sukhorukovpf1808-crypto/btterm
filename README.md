# Гагарин Пульт (BTTerm)

Android-приложение (SPP-Bluetooth) для прошивки космолёта «Гагарин» v5.0.

## Как получить APK без Android Studio

1. Создайте репозиторий на GitHub.
2. Загрузите содержимое этой папки в корень репозитория (Add file → Upload files).
3. GitHub Actions соберёт APK автоматически (файл .github/workflows/build.yml уже внутри).
4. Вкладка Actions → последний запуск → артефакт `app-debug` → скачайте APK.

## Как собрать в Android Studio (локально)

1. Android Studio → File → Open → папка проекта.
2. Build → Build Bundle(s)/APK(s) → Build APK(s).
3. APK: app/build/outputs/apk/debug/app-debug.apk.

## Установка на телефон

1. Перенесите APK на телефон, откройте — разрешите установку из неизвестных источников.
2. Спарьте телефон с HC-05/ESP32 (PIN 1234 для HC-05).
3. Приложение: «Устройства» → выбор → авторизация кодом проходит автоматически.

## Настройки

- BT_AUTH_CODE / инженерка / SIM-код: константы AUTH_CODE, ENG_CODE, SIM_CODE в MainActivity.kt.
- Keepalive: раз в 2 минуты шлёт телеметрию T, чтобы сессия не умерла через 5 минут.
- В инженерном меню keepalive молчит (там T = калибровка тормоза).
