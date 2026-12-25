# FemaleGenderSyncPlugin

Серверный relay-плагин для **Paper 26.2** (Java 21), обеспечивающий синхронизацию протокола **Wildfire's Female Gender Mod v5.1.x** (`female_gender_mod:*`, protocol v2) между игроками на сервере.

## Возможности
- Релей пакетов `female_gender_mod:*` между клиентами с установленным модом без модификации самого сервера Paper.
- Настраиваемое debug-логирование (`config.yml` → `debug: true/false`).
- Автотест `FemaleGenderSyncCheck.java`.

## Структура
- `src/main/java/com/novisvet/femalegendersync/FemaleGenderSyncPlugin.java` — основной класс плагина.
- `src/main/resources/plugin.yml`, `config.yml` — манифест и конфигурация.
- `src/test/java/com/novisvet/femalegendersync/FemaleGenderSyncCheck.java` — тесты логики релея.
