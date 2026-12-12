# home-power

Вимикає розетки Tuya (бойлери, обігрівач, кондиціонер, T34) за графіком відключень ДТЕК Дніпро,
черга **17.1**: вимикає за 10 хв до відключення, вмикає через 15 хв після (по одній розетці за запуск).
Пише навантаження всіх розеток у гілку `state` (файл `load_log.csv`).

Секрети (Settings → Secrets and variables → Actions → Secrets): `TUYA_ACCESS_ID`, `TUYA_ACCESS_SECRET`.
Змінна (Variables, необов'язково): `TUYA_REGION` = `eu` (Central Europe).

Налаштування — `config.json` (черга, хвилини, список розеток, `control: false` = лише стежити).
Перевірити графік вручну: `python controller.py --show-outages`.
