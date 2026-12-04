# U-AVF 1.2.5

[Русский](#русский)

## Device support

Ubuntu, Windows and the compatibility check ship with the same EDK2 firmware. U-AVF probes the AVF methods available on the device and saves the configuration that passed the compatibility check. VM launches reuse that profile. Run the check again from **Settings → Checks and tests** to refresh it.

## Ubuntu

- GNOME X11 uses llvmpipe by default. Softpipe is available as a software fallback. H.264 carries the desktop image to Android.
- The temporary session starts from the official Ubuntu ISO and leaves Setup closed. Set CPU and RAM in the temporary session menu.
- The installer shares its selected X11 session with the capture and input services. This fixes a case where the login screen appeared but clicks never reached it.
- A new disk appears in the workspace only after its partition table passes validation. An interrupted build leaves a temporary file that U-AVF removes on retry. The installer still reserves 2 GiB on Android.

## Windows 11 ARM64 Experimental

- Select a supported Windows ARM64 ISO in Android's file picker. Automatic installation builds its WinPE media from that ISO, then starts Setup on the workspace disk.
- The installer registers the display broker for automatic startup and disables Fast Startup on new installations. Existing Windows disks retain their settings.
- U-AVF clears temporary files left by interrupted preparation. After Setup reboots Windows, the app reconnects to the display. Initial Windows setup can take several minutes.

## Interface and diagnostics

- Workspace menus use rounded controls. The selected settings icon stays white, and theme wallpapers fade when you change the theme.
- Diagnostics run in seven expandable sections and keep a local English technical log for export.
- Opt-in compatibility reports are grouped by manufacturer, model and anonymous installation ID. Error reports attach to the latest shared run when available. Disk-space errors stay on the device.

## Test coverage

The Tab S11 passed 26 compatibility checks. Build 107 booted a new Ubuntu workspace to the installer with llvmpipe. A separate Windows test installed 26H2 and reached initial setup after reboot. Installed Ubuntu login and input, Windows cold boot after shutdown, and a physical API 36 run still need verification. Mavk is disabled in 1.2.5. Windows WDDM remains in development.

[Test results](UAVF125-COMPATIBILITY-STATUS.md) · [Build guide](RELEASE_BUILD.md) · [Privacy](PRIVACY.md) · [Third-party components](THIRD_PARTY_COMPLIANCE.md)

## Русский

### Совместимость

Ubuntu, Windows и диагностика используют общую прошивку EDK2. U-AVF проверяет доступные на устройстве методы AVF и сохраняет конфигурацию, с которой прошла диагностика. Она используется при запуске виртуальных машин. Повторить проверку можно в разделе **Настройки → Проверки и тесты**.

### Ubuntu

- GNOME X11 по умолчанию использует llvmpipe. Softpipe доступен как резервный программный режим. Изображение рабочего стола передаётся в Android через H.264.
- Временная сессия запускается с официального ISO Ubuntu. Установщик сам не открывается. Процессор и память настраиваются в меню временной сессии.
- Службы захвата и ввода используют одну X11-сессию. Раньше экран входа мог быть виден, хотя нажатия до него не доходили.
- Новый диск появляется в воркспейсе после проверки разметки. Если создание прервалось, при повторной попытке U-AVF удалит временный файл. Резерв в 2 ГиБ на Android сохраняется.

### Windows 11 ARM64 Experimental

- Выберите поддерживаемый ISO Windows ARM64 через файловый менеджер Android. При автоматической установке U-AVF готовит WinPE из этого образа и запускает установку на диск воркспейса.
- Мастер регистрирует службу видеовывода для автоматического запуска и отключает быстрый запуск Windows в новых установках. Настройки уже установленных систем сохраняются.
- U-AVF удаляет временные файлы, оставшиеся после прерванной подготовки. После перезагрузки установщика приложение заново подключает экран. Первоначальная настройка Windows может занять несколько минут.

### Интерфейс и диагностика

- У меню воркспейсов скруглённые элементы. Иконка выбранного раздела настроек остаётся белой, а при смене темы обои меняются плавно.
- В диагностике семь разворачиваемых разделов. Технический журнал можно экспортировать на английском.
- Отчёты отправляются с согласия пользователя и группируются по производителю, модели и анонимному идентификатору установки. Ошибку можно приложить к последнему отправленному отчёту. Ошибки нехватки места остаются на устройстве.

### Что проверено

Tab S11 прошёл 26 проверок совместимости. Сборка 107 запустила установщик Ubuntu на новом диске с llvmpipe. В отдельном тесте Windows 26H2 установилась и после перезагрузки дошла до первоначальной настройки. Вход и ввод в установленной Ubuntu, холодный запуск Windows после выключения и проверка на физическом устройстве с AVF API 36 ещё открыты. Mavk в 1.2.5 отключён. WDDM для Windows в разработке.

[Результаты](UAVF125-COMPATIBILITY-STATUS.md) · [Сборка](RELEASE_BUILD.md) · [Приватность](PRIVACY.md) · [Сторонние компоненты](THIRD_PARTY_COMPLIANCE.md)
