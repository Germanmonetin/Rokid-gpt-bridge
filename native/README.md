# Rokid Native — RV101

Новый нативный Android-проект, независимый от AIUI. Версия 0.1.0: диагностика
реального устройства. Исходники написаны по документации SDK; сборка и
совместимость конкретной китайской прошивки должна быть проверена на железе.

Два приложения:
- phone: официальное разрешение в Hi Rokid через CXR-L 1.1.2, сеанс CUSTOM_VIEW,
  текст на дисплее, измерение микрофона в памяти 5 секунд, системный TTS,
  открытие официального ChatGPT отдельно.
- glasses: самостоятельное приложение для YodaOS-Sprite Android API 31,
  портретный зелёный HUD и проверка встроенного микрофона после разрешения.
  Установка через поддерживаемый производителем способ ещё подлежит проверке.

Ни одно приложение не содержит паролей, API-ключей или идентификаторов очков.
Звук не сохраняется и не отправляется на сервер. ChatGPT не интегрирован:
персональные чаты и память недоступны через OpenAI API. Следующий этап после
проверки связи — серверная интеграция API, фото по явной команде и управление
с дужки. Не заменяет Hi Rokid, не модифицирует прошивку.

## Сборка
JDK 17, Android SDK API 35, Gradle 8.9.
В этой папке выполните gradle :phone:assembleDebug :glasses:assembleDebug.
Зависимость CXR-L загружается из официального Maven Rokid.
APK находятся в phone/build/outputs/apk/debug и glasses/build/outputs/apk/debug.
Не устанавливайте неподтверждённые пакеты и не отключайте защиту устройства.
Проверяйте версию и контрольную сумму файла.

## Первая проверка
1. Подключить очки в штатном Hi Rokid. В телефонной версии нажать «Проверить Hi Rokid».
2. «Разрешить доступ к очкам» — подтвердить разрешения только в Hi Rokid.
3. «Подключить дисплей». Успех — видимый текст на очках, не просто команда.
4. Сказать фразу при явном тесте микрофона. Проверить изменение уровня на смартфоне.
5. Нажать тест звука, убедиться, что слышно именно через очки.
6. Закрыть сеанс. Если не работает, записать только статус приложения и версию Hi Rokid.

SDK: https://developerdoc.rokid.com/sdk?lang=en

## Версия 0.2.0 — два режима

- «Мой ChatGPT»: официальный ChatGPT, пользователь самостоятельно открывает свой чат и включает Voice; приложение не считывает сессию, историю или пароль. Bluetooth-аудиомаршрут проверяется на телефоне.
- «Ассистент в очках»: отдельный API-диалог с GPT для очков; вопрос с клавиатуры или запись с микрофона очков по явной команде, максимум 20 секунд, WAV 16 кГц/mono/PCM16. Ответ приходит текстом в очки и озвучивается системным русским TTS. Контекст последних пяти пар реплик остаётся в памяти телефона до выхода/нового диалога; передаётся по HTTPS при очередном запросе. Запись не хранится на диске. Нет фонового прослушивания. При уходе приложения в фон запись отменяется.
- Личный сервер `rokid.canfix.com.py`, код подключения хранится в Android Keystore. API-ключ хранится только на сервере. API оплачивается отдельно (или используется доступный API-кредит).
- Пакет телефона `py.german.rokid.phone.voice` устанавливается рядом с прежней проверочной версией, её не нужно удалять. Закройте предыдущий сеанс Rokid перед подключением.
- `gateway/server.py`: проверка токена, ограничение запросов, транскрипция через gpt-transcribe, запрос Responses API через gpt-6.1-terra (настраивается сервером), store=false. Без обращения к API в тестах.
- После запуска шлюза: пользователь конфигурирует API-ключ через защищённую настройку на сервере; секреты не передаются в чат, GitHub или APK.
- Проверка: `cd gateway && python3 -m unittest -v`. Вопросы по API на реальных очках требуют теста после настройки ключа.

## Rokid Hub — v0.3.0, experimental (glasses-launcher branch)

Install only the bundled phone APK from the Rokid Hub Android workflow. It has a
different package ID from earlier diagnostics, so no replacement is required.
Keep Hi Rokid connected; open the new application, request permission to launch
an app on the glasses, then press the button to install and start the Hub.
Keep the phone unlocked in the Hub for the first test. On the glasses, select
"Проверить команду" before selecting "ChatGPT на телефоне". The phone log should
confirm the first command. The ChatGPT option opens the real installed Android app
if available. The browser option sends an actual HTTPS intent on the glasses;
availability of a browser and its login are not guaranteed. The APK is installed
through CXR-L CUSTOM_APP; this is not an AIX package or a system launcher replacement.
The prior diagnostics and API client are preserved. Native menu installation,
input mapping and bidirectional commands require testing on RV101 hardware.
Gallery, media controls and saved chats are planned, not present in v0.3.

## 0.3.1 — authorization reuse

The phone app requests the normal MEDIA/MICROPHONE authorization once and stores
only the SDK-issued token encrypted with Android Keystore. Connecting and opening
ChatGPT no longer discard a valid authorization; a closed or paused session can
be reopened using the cached token. If the SDK explicitly reports an expired or
unauthenticated token, the saved authorization is removed and the user must
approve again. The user can delete the local token or revoke access in Hi Rokid.
The phone app uses a new package ID so the prior debug-signed version stays intact.
The glasses APK is reused byte-for-byte from the successful 0.3.0 artifact to
retain its existing signature. For future development, configure durable signing
and retain the approved glasses package; the pinned CI artifact expires after
90 days. First use: choose "Открыть меню в очках", approve once, choose it again if
the phone returned before the menu started. Install only if the menu is missing.
Physical-device testing is still required.

## Rokid Hub 0.4.0

A native, paginated HUD with six actual modules: saved private ChatGPT chat links,
official phone ChatGPT app, optional server-based voice assistant, camera,
private gallery with monochrome HUD thumbnails, and user-selected local audio.
No browser launch on glasses and no credential collection. All bookmarks,
original photos and user-selected audio URIs stay on the phone; only brief
display metadata and a one-bit thumbnail cross the glasses link. Explicit
camera/mic permissions are requested through the public Rokid SDK. API voice
requires a working configured gateway and does not access ChatGPT account history.
The debug build uses new phone/glasses package IDs to avoid conflicts with
previous ephemeral debug signatures. Keep the old version until this build is
tested on hardware; production updates need persistent signing credentials.
