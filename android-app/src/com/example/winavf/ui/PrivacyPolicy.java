// SPDX-License-Identifier: LicenseRef-UAVF-1.0
package com.example.winavf.ui;

/** The in-app privacy notice, ordered by UiLanguage.NAMES. */
final class PrivacyPolicy {
    private PrivacyPolicy() {}

    static String current() {
        return switch (UiLanguage.selected()) {
            case 0 -> """
                    Локальная работа
                    Виртуальные диски, изображение, звук, ввод и текстовый буфер обмена остаются на устройстве. Общий буфер выключен по умолчанию. Диагностика хранит до 12 последних проверок. Экспорт выполняется вручную и может содержать сведения об устройстве и вывод гостевой системы.

                    Отчёты о совместимости
                    С вашего согласия U-AVF отправляет в Google Firebase отчёт о проверке AVF. В отчёте указаны производитель и модель, конфигурация памяти и процессоров, версии приложения и Android, уровень API, результаты тестов, случайный ID проверки, версия схемы, отметка согласия и время отправки. Отчёты группируются по производителю, модели и анонимному ID установки. При сбое отчёт может содержать этап, код ошибки, класс исключения, операцию AVF и запрошенный объём памяти VM. Разработчик использует их для расширения списка поддерживаемых устройств.

                    Если доступны, отчёт включает версию модуля AVF, контрольную сумму SHA-256 его JAR и сигнатуры методов AVF. Сам JAR остаётся на устройстве.

                    Firebase связывает отчёты с идентификатором анонимного аккаунта и получает сетевые метаданные. В отчёт не входят пароли, буфер обмена, файлы гостевой системы, скриншоты, звук или полные технические журналы.

                    Сообщения об ошибках
                    Если в окне ошибки выбрать «Сообщить и выйти», U-AVF отправит в Firebase тип гостевой ОС, действие, категорию ошибки, версии приложения и Android API и, если доступен, код ошибки. Ошибка добавляется к последнему отправленному отчёту или к анонимной установке, если отчётов ещё нет. Технические журналы остаются на устройстве.

                    Ваш выбор
                    Отправку можно отключить на экране проверки. Проверка и виртуальные машины работают и без неё. Отключение не удаляет ранее отправленные отчёты. Сейчас для них нет автоматического срока удаления или кнопки удаления в приложении.

                    Связь с разработчиком
                    dt0-imsyu · https://github.com/dt0-imsyu/U-AVF/issues
                    Не публикуйте пароли, токены и личные файлы.
                    """;
            case 2 -> """
                    Funcionamiento local
                    Los discos virtuales, la imagen, el audio, la entrada y el portapapeles permanecen en el dispositivo. El portapapeles compartido está desactivado de forma predeterminada. Diagnóstico guarda las últimas 12 pruebas. La exportación es manual y puede incluir información del dispositivo y mensajes del sistema invitado.

                    Informes de compatibilidad
                    Con tu consentimiento, U-AVF envía a Google Firebase un informe de la prueba AVF. Incluye fabricante, modelo, configuración de memoria y procesadores, versiones de la aplicación y Android, nivel de API, resultados, ID aleatorio de la prueba, versión del esquema, consentimiento y hora de envío. Los informes se agrupan por fabricante, modelo e identificador anónimo de la instalación. Si una prueba falla, el informe puede incluir la etapa, el código, la clase de excepción, la operación AVF y la memoria solicitada.

                    Si se pueden obtener, el informe incluye la versión del módulo AVF, el SHA-256 de su JAR y las firmas de sus métodos. El archivo JAR permanece en el dispositivo.

                    Firebase asocia los informes a un identificador de cuenta anónima y recibe metadatos de conexión. Los informes no incluyen contraseñas, contenido del portapapeles, archivos del invitado, capturas de pantalla, audio ni registros técnicos completos.

                    Informes de errores
                    Si eliges informar y salir, U-AVF envía a Firebase el sistema invitado, la operación, la categoría del error, la versión de la aplicación, el nivel de API de Android y, si está disponible, el código de error. El error se añade al último informe enviado o, si aún no existe, a la instalación anónima. Los registros técnicos se quedan en el dispositivo.

                    Tu elección
                    Puedes desactivar el envío en la pantalla de comprobación. Las pruebas y las máquinas virtuales funcionan igualmente. Desactivar el envío no borra los informes previos. No hay un plazo automático de eliminación ni una opción para borrarlos desde la aplicación.

                    Contacto con el desarrollador
                    dt0-imsyu · https://github.com/dt0-imsyu/U-AVF/issues
                    No publiques contraseñas, tokens ni archivos privados.
                    """;
            case 3 -> """
                    Lokaler Betrieb
                    Virtuelle Laufwerke, Bild, Ton, Eingaben und die Text-Zwischenablage bleiben auf dem Gerät. Die gemeinsame Zwischenablage ist standardmäßig aus. Die Diagnose speichert bis zu zwölf aktuelle Prüfergebnisse. Ein Export erfolgt manuell und kann Geräteinformationen und Ausgaben des Gastsystems enthalten.

                    Kompatibilitätsberichte
                    Mit Ihrer Einwilligung sendet U-AVF den AVF-Prüfbericht an Google Firebase. Er enthält Hersteller, Modell, Speicher- und Prozessorkonfiguration, App- und Android-Version, API-Stufe, Prüfergebnisse, eine zufällige Prüf-ID, Schemaversion, Einwilligung und Übermittlungszeit. Die Berichte werden nach Hersteller, Modell und anonymer Installations-ID gruppiert. Bei Fehlern können Prüfschritt, Fehlercode, Ausnahmeklasse, AVF-Vorgang und angeforderter VM-Speicher enthalten sein.

                    Wenn verfügbar, enthält der Bericht die Version des AVF-Moduls, den SHA-256-Wert seiner JAR-Datei und die AVF-Methodensignaturen. Die JAR-Datei bleibt auf dem Gerät.

                    Firebase ordnet die Berichte einer anonymen Konto-ID zu und erhält Verbindungsmetadaten. Passwörter, Zwischenablageinhalte, Gastdateien, Bildschirmfotos, Audio und vollständige technische Protokolle sind nicht Teil des Berichts.

                    Fehlerberichte
                    Wenn Sie „Melden und beenden“ wählen, sendet U-AVF das Gastsystem, den Vorgang, die Fehlerkategorie, die App-Version, die Android-API-Stufe und gegebenenfalls den Fehlercode an Firebase. Der Fehler wird dem zuletzt gesendeten Bericht zugeordnet. Gibt es noch keinen Bericht, wird er der anonymen Installation zugeordnet. Technische Protokolle bleiben auf dem Gerät.

                    Ihre Entscheidung
                    Sie können die Übermittlung auf der Prüfseite deaktivieren. Prüfungen und virtuelle Maschinen funktionieren weiterhin. Das Ausschalten löscht keine früheren Berichte. Es gibt weder eine automatische Löschfrist noch eine Löschfunktion in der App.

                    Kontakt zum Entwickler
                    dt0-imsyu · https://github.com/dt0-imsyu/U-AVF/issues
                    Veröffentlichen Sie keine Passwörter, Tokens oder privaten Dateien.
                    """;
            case 4 -> """
                    本地运行
                    虚拟磁盘、画面、音频、输入和文本剪贴板均保留在设备上。默认关闭共享剪贴板。诊断功能保留最近 12 次检查。诊断报告由用户手动导出，可能包含设备信息和虚拟机的输出。

                    兼容性报告
                    经你同意，U-AVF 会向 Google Firebase 发送 AVF 测试报告。报告包括制造商、型号、内存和处理器配置、应用和 Android 版本、API 级别、测试结果、随机测试标识、报告格式版本、同意记录和提交时间。报告按制造商、型号和匿名安装标识分组。检查失败时，报告还可能包括失败阶段、错误代码、异常类、AVF 操作和申请的虚拟机内存。

                    如果可用，报告还包含 AVF 模块版本、JAR 的 SHA-256 哈希及 AVF 方法签名。JAR 文件保留在设备上。

                    Firebase 将报告与匿名账号标识关联，并接收网络连接元数据。报告不含密码、剪贴板内容、虚拟机文件、截图、音频或完整技术日志。

                    错误报告
                    选择报告并退出时，U-AVF 会向 Firebase 发送虚拟机系统、操作、错误类别、应用版本、Android API 级别以及可用的错误代码。错误会关联到最近一次已发送的报告。如果尚未发送报告，则关联到匿名安装标识。技术日志保留在设备上。

                    你的选择
                    可在兼容性检查页面关闭发送。关闭后仍可进行检查和运行虚拟机。关闭发送不会删除已提交的报告。目前没有自动删除期限，也无法在应用内删除已提交的报告。

                    联系开发者
                    dt0-imsyu · https://github.com/dt0-imsyu/U-AVF/issues
                    请勿公开密码、令牌或私人文件。
                    """;
            case 5 -> """
                    端末内での動作
                    仮想ディスク、画面、音声、入力、テキストのクリップボードは端末内に留まります。共有クリップボードは初期設定でオフです。診断には直近 12 件の検査結果が保存されます。手動で書き出すレポートには端末情報やゲストの出力が含まれる場合があります。

                    互換性レポート
                    同意した場合、U-AVF は AVF の検査結果を Google Firebase に送信します。メーカー、モデル、メモリと CPU の構成、アプリと Android のバージョン、API レベル、検査結果、ランダムな検査 ID、スキーマのバージョン、同意記録、送信時刻が含まれます。レポートはメーカー、モデル、匿名のインストール ID ごとに分類されます。検査に失敗した場合は、段階、エラーコード、例外クラス、AVF の操作、要求した VM メモリが含まれる場合があります。

                    取得できる場合は、AVF モジュールのバージョン、JAR の SHA-256 ハッシュ、AVF メソッドのシグネチャも含まれます。JAR ファイルは端末内に留まります。

                    Firebase はレポートを匿名アカウントの識別子に関連付け、接続のメタデータを受け取ります。レポートにパスワード、クリップボードの内容、ゲストのファイル、画面キャプチャ、音声、完全な技術ログは含まれません。

                    エラーレポート
                    報告して終了する操作を選ぶと、U-AVF はゲスト OS、操作、エラーの種類、アプリのバージョン、Android API レベル、取得できた場合はエラーコードを Firebase に送信します。エラーは最後に送信したレポートに関連付けられます。未送信の場合は、匿名のインストール ID に関連付けられます。技術ログは端末内に留まります。

                    送信の設定
                    互換性検査画面で送信を無効にできます。無効にしても検査や仮想マシンは使えます。すでに送信したレポートは削除されません。自動削除の期限やアプリ内の削除機能はありません。

                    開発者への連絡
                    dt0-imsyu · https://github.com/dt0-imsyu/U-AVF/issues
                    パスワード、トークン、個人ファイルは公開しないでください。
                    """;
            default -> """
                    Local operation
                    Virtual disks, display, audio, input and the text clipboard stay on your device. Clipboard sharing is off by default. Diagnostics keeps the last 12 checks. You can export reports manually. Exports may include device details and guest output.

                    Compatibility reports
                    With your consent, U-AVF sends the AVF test report to Google Firebase. It includes manufacturer, model, memory and CPU configuration, app and Android versions, API level, test outcomes, a random test ID, the schema version, your consent and the submission time. Reports are grouped by manufacturer, model and anonymous installation ID. A failed check can include its stage, error code, exception class, AVF operation and requested VM memory.

                    When available, the report includes the AVF module version, the JAR’s SHA-256 hash and AVF method signatures. The JAR itself stays on the device.

                    Firebase associates reports with an anonymous account identifier and receives connection metadata. Reports exclude passwords, clipboard contents, guest files, screenshots, audio and full technical logs.

                    Error reports
                    If you choose Report and exit, U-AVF sends the guest OS, operation, error category, app version, Android API level and any available error code to Firebase. The error is attached to the latest submitted report, or to the anonymous installation if there is no submitted report. Technical logs stay on your device.

                    Your choice
                    Turn sharing off on the compatibility screen. Testing and virtual machines still work. Turning it off does not delete earlier reports. There is no automatic expiry or in-app deletion for submitted reports.

                    Developer contact
                    dt0-imsyu · https://github.com/dt0-imsyu/U-AVF/issues
                    Keep passwords, tokens and private files out of public issues.
                    """;
        };
    }
}
