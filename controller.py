#!/usr/bin/env python3
"""Контролер розеток Tuya за графіком відключень ДТЕК Дніпро (черга 17.1).

Що робить кожен запуск (раз на ~5 хв, GitHub Actions):
  1. Тягне відкриті дані графіка і будує вікна «без світла» для черги.
  2. ВИМИКАЄ розетки за OFF_BEFORE хв до початку відключення і тримає вимкненими.
  3. ВМИКАЄ назад (лише ті, що були ввімкнені до відключення) через ON_AFTER хв
     після кінця відключення. Перевірки реальної наявності світла немає — за вибором власника.
  4. Пише навантаження (Вт, В, А) з усіх розеток у load_log.csv.

Запуск:  python controller.py [--dry-run] [--now 2026-12-12T13:00:00+02:00] [--state-dir state]
Ключі беруться зі змінних середовища: TUYA_ACCESS_ID, TUYA_ACCESS_SECRET, TUYA_REGION (eu).
"""
import argparse, csv, json, os, sys, urllib.request
from datetime import datetime, timedelta, date, time as dtime
from zoneinfo import ZoneInfo

KYIV = ZoneInfo("Europe/Kyiv")
HERE = os.path.dirname(os.path.abspath(__file__))
SCHEDULE_URL = "https://raw.githubusercontent.com/Baskerville42/outage-data-ua/main/data/dnipro.json"


def load_config():
    with open(os.path.join(HERE, "config.json"), encoding="utf-8") as f:
        return json.load(f)


# ───────────────────────── графік ─────────────────────────

# значення клітинок години: час у цій половині години БЕЗ світла?  (перша, друга половина)
SLOT_OFF = {
    "yes": (False, False),
    "no": (True, True),
    "maybe": (True, True),       # «можливо відключення» — вважаємо відключенням (обережно)
    "first": (True, False),
    "mfirst": (True, False),
    "second": (False, True),
    "msecond": (False, True),
}


def day_cells(hours):
    """hours: {"1": "no", ... "24": "yes"} -> список із 48 bool (True = без світла), по 30 хв."""
    cells = []
    for h in range(1, 25):
        a, b = SLOT_OFF.get(hours.get(str(h), "yes"), (False, False))
        cells += [a, b]
    return cells


def build_outages(data, queue, now):
    """Повертає список (start, end) без світла (aware datetime, Київ) за вчора..післязавтра."""
    fact = (data.get("fact") or {}).get("data") or {}
    preset = (data.get("preset") or {}).get("data", {}).get(queue, {})
    fact_by_date = {}
    for ts, groups in fact.items():
        d = datetime.fromtimestamp(int(ts), KYIV).date()
        if queue in groups:
            fact_by_date[d] = groups[queue]
    today = now.astimezone(KYIV).date()
    cells_all, origin = [], None
    for off in range(-1, 3):
        d = today + timedelta(days=off)
        hours = fact_by_date.get(d) or preset.get(str(d.isoweekday()), {})
        if origin is None:
            origin = datetime.combine(d, dtime(0, 0), KYIV)
        cells_all += day_cells(hours)
    outages, cur = [], None
    for i, off in enumerate(cells_all):
        t = origin + timedelta(minutes=30 * i)
        if off and cur is None:
            cur = t
        elif not off and cur is not None:
            outages.append((cur, t))
            cur = None
    if cur is not None:
        outages.append((cur, origin + timedelta(minutes=30 * len(cells_all))))
    return outages, (today in fact_by_date)


def current_cut(outages, now, off_before, on_after):
    """Вікно «розетки мають бути вимкнені»: [start-off_before, end+on_after). Повертає (id, start, end) або None."""
    wins = sorted((s - off_before, e + on_after) for s, e in outages)
    merged = []
    for s, e in wins:
        if merged and s <= merged[-1][1]:
            merged[-1][1] = max(merged[-1][1], e)
        else:
            merged.append([s, e])
    for s, e in merged:
        if s <= now < e:
            return s.isoformat(), s, e
    return None


def fetch_schedule(state_dir):
    cache = os.path.join(state_dir, "schedule_cache.json")
    try:
        req = urllib.request.Request(SCHEDULE_URL, headers={"User-Agent": "home-power/1.0"})
        with urllib.request.urlopen(req, timeout=30) as r:
            data = json.loads(r.read().decode("utf-8"))
        with open(cache, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False)
        return data, "live"
    except Exception as e:  # noqa
        print(f"!! не вдалося завантажити графік: {e}", file=sys.stderr)
        if os.path.exists(cache):
            with open(cache, encoding="utf-8") as f:
                return json.load(f), "cache"
        return None, "none"


# ───────────────────────── Tuya ─────────────────────────

class TuyaCloud:
    def __init__(self, region, key, secret, any_device):
        import tinytuya
        self.c = tinytuya.Cloud(apiRegion=region, apiKey=key, apiSecret=secret, apiDeviceID=any_device)

    def status(self, dev):
        r = self.c.getstatus(dev)
        if isinstance(r, dict) and (str(r.get("Err")) == "913" or "quota" in str(r.get("Payload", "")).lower()):
            self.quota_hit = True                      # безкоштовний ліміт викликів Tuya вичерпано
        if not isinstance(r, dict) or not r.get("success"):
            return None
        return {x["code"]: x["value"] for x in r.get("result", [])}

    def command(self, dev, code, value):
        r = self.c.sendcommand(dev, {"commands": [{"code": code, "value": value}]})
        return bool(isinstance(r, dict) and r.get("success"))


class DryCloud:
    """Для --dry-run та тестів: нічого не відправляє, стан тримає в пам'яті."""
    def __init__(self, devices):
        self.s = {d["id"]: {"switch_1": True, "relay_status": "memory", "cur_power": 0} for d in devices}
        self.log = []

    def status(self, dev):
        return dict(self.s[dev])

    def command(self, dev, code, value):
        self.log.append((dev, code, value))
        self.s[dev][code] = value
        return True


def grid_update(state, sts, cfg, now):
    """Напруга як «датчик мережі»: станція тримає 217–221 В, мережа — майже завжди поза цією смугою.
    Свіжими вважаємо показання холодильника (завжди під навантаженням) і ті розетки, чия напруга змінилась."""
    lo, hi = cfg.get("station_band", [217.0, 221.0])
    ref = cfg.get("grid_ref_id")
    g = state.setdefault("grid", {"volt": {}, "on_since": None})
    ev_off = False
    n_out = 0
    n_in_changed = 0
    ref_in_changed = False
    ref_out = False
    for did, st in sts.items():
        v = (st or {}).get("cur_voltage")
        if v is None:
            continue
        v = v / 10
        prev = g["volt"].get(did)
        g["volt"][did] = v
        if did in cfg.get("grid_ignore", []):          # розетки з «застиглими» даними не враховуємо
            continue
        lo, hi = cfg.get("station_bands", {}).get(did, cfg.get("station_band", [217.0, 221.0]))
        changed = prev is not None and v != prev
        if did != ref and not changed:
            continue
        if v < lo or v > hi:
            n_out += 1
            ref_out = ref_out or did == ref
        elif changed or did == ref:
            ev_off = ev_off or changed
            if changed:
                n_in_changed += 1
                ref_in_changed = ref_in_changed or did == ref
    # «світла нема» (станція): у смузі змінилась напруга холодильника або щонайменше двох розеток
    ev_station = ref_in_changed or n_in_changed >= 2
    # «світло є» лише якщо поза смугою холодильник АБО щонайменше дві розетки одразу (одна — випадковість)
    ev_on = ref_out or n_out >= 2
    if ev_on:
        g["last_ev_on"] = now.isoformat()
        g["no_grid"] = False
        g["st_cnt"] = 0
        g["station_since"] = None
    elif ev_station:
        if not g.get("station_since"):
            g["station_since"] = now.isoformat()
            g["st_cnt"] = 0
        g["st_cnt"] = g.get("st_cnt", 0) + 1
        # «світла нема» лише коли ознаки станції повторились у кількох звітах і тривають >= 3 хв (одне показання — випадковість)
        if g["st_cnt"] >= 2 and now - datetime.fromisoformat(g["station_since"]) >= timedelta(minutes=3) and not g.get("no_grid"):
            g["no_grid_since"] = g["station_since"]
            g["no_grid"] = True
    if ev_off and not ev_on:
        g["on_since"] = None
    elif ev_on and not g.get("on_since"):
        g["on_since"] = now.isoformat()
    # застаріле свідчення (давно не підтверджене) скидаємо
    le = g.get("last_ev_on")
    if g.get("on_since") and (not le or now - datetime.fromisoformat(le) > timedelta(minutes=20)):
        g["on_since"] = None
    return g


def _sw(cloud, ds, did, code, val, now):
    """Команда реле + запам'ятати, що ми самі наказали (щоб відрізнити ручне втручання від своїх команд)."""
    ok = cloud.command(did, code, val)
    ds["last_cmd"], ds["last_cmd_at"], ds["confirmed"] = bool(val), now.isoformat(), False
    return ok


def _expected(ds, now):
    """Який стан розетки ми очікуємо за своїми командами і таймерами в самій розетці. None = невідомо."""
    e = ds.get("last_cmd")
    if e is None:
        return None
    ct = ds.get("cd_target")
    if ds.get("cd_pending") and ct:
        t = datetime.fromisoformat(ct)
        if now < t + timedelta(minutes=5):
            if now >= t - timedelta(minutes=1):
                return None                     # таймер спрацьовує просто зараз — стан невизначений
        else:
            e = (ds.get("cd_kind", "on") == "on")   # таймер вже мав спрацювати
    return e


def switch_code(status):
    for c in ("switch_1", "switch"):
        if c in status:
            return c
    return None


# ───────────────────────── головна логіка ─────────────────────────

_SCHED = ""


def sched_line(outages, now, n=3):
    """Коротко 3 періоди графіка: поточний і два наступні, напр. «🔴 нема до 15:30 → 🟢 15:30–19:00 → 🔴 19:00–23:30»."""
    outs = []
    for s0, e0 in sorted(o for o in outages if o[1] > now):
        if outs and s0 <= outs[-1][1]:
            outs[-1] = (outs[-1][0], max(outs[-1][1], e0))
        else:
            outs.append((s0, e0))
    if not outs:
        return ""
    f = lambda t: t.astimezone(KYIV).strftime("%H:%M")
    segs = []                                     # (світло_є, початок, кінець|None)
    cur_t = now
    if outs[0][0] <= now:
        segs.append((False, now, outs[0][1])); cur_t = outs[0][1]; outs = outs[1:]
    for s0, e0 in outs:
        if s0 > cur_t:
            segs.append((True, cur_t, s0))
        segs.append((False, s0, e0)); cur_t = e0
    segs.append((True, cur_t, None))
    out = []
    for i, (lit, a, b) in enumerate(segs[:n]):
        ic = "🟢" if lit else "🔴"
        if i == 0:
            out.append(f"{ic} {'є світло' if lit else 'нема світла'} до {f(b)}" if b else f"{ic} є світло")
        else:
            out.append(f"{ic} {f(a)}–{f(b)}" if b else f"{ic} з {f(a)}")
    return " → ".join(out)


def notify(text, buttons=True):
    """Сповіщення в ntfy (JSON, щоб працювала кирилиця). До кожного — кнопки керування з телефона."""
    topic = os.environ.get("NTFY_TOPIC", "").strip()
    if not topic:
        return
    if _SCHED:
        text = text + "\n" + _SCHED
    msg = {"topic": topic, "message": text}
    if buttons:
        cmd = "https://ntfy.sh/" + topic + "-cmd"
        msg["actions"] = [
            {"action": "http", "label": "⛔ Вимкнути все", "url": cmd, "method": "POST", "body": "off", "clear": True},
            {"action": "http", "label": "✅ Дозволити знову", "url": cmd, "method": "POST", "body": "on", "clear": True},
        ]
    try:
        req = urllib.request.Request("https://ntfy.sh/", data=json.dumps(msg).encode("utf-8"),
                                     headers={"Content-Type": "application/json"}, method="POST")
        urllib.request.urlopen(req, timeout=8).read()
    except Exception as e:
        print("  notify error:", e)


def poll_cmd(state):
    """Команди з кнопок телефона: тема <NTFY_TOPIC>-cmd, повідомлення 'off' або 'on'. Повертає останню нову команду."""
    topic = os.environ.get("NTFY_TOPIC", "").strip()
    if not topic:
        return None
    try:
        raw = urllib.request.urlopen(f"https://ntfy.sh/{topic}-cmd/json?poll=1&since=10m", timeout=8).read().decode("utf-8")
    except Exception as e:
        print("  poll error:", e)
        return None
    seen = state.setdefault("cmd_seen", [])
    cmd = None
    for line in raw.splitlines():
        try:
            m = json.loads(line)
        except Exception:
            continue
        if m.get("event") != "message" or m.get("id") in seen:
            continue
        seen.append(m["id"])
        txt = (m.get("message") or "").strip().lower()
        if txt in ("off", "on"):
            cmd = txt
    del seen[:-30]
    return cmd


def run(now, state_dir, cloud, cfg, dry=False, schedule=None):
    os.makedirs(state_dir, exist_ok=True)
    state_path = os.path.join(state_dir, "state.json")
    state = json.load(open(state_path, encoding="utf-8")) if os.path.exists(state_path) else {"devices": {}}

    data, src = (schedule, "given") if schedule else fetch_schedule(state_dir)
    if data is None:
        print("Немає ні графіка, ні кешу — нічого не чіпаю.")
        return 1
    outages, have_today = build_outages(data, cfg["queue"], now)
    off_b, on_a = timedelta(minutes=cfg["off_before_min"]), timedelta(minutes=cfg["on_after_min"])
    cut = current_cut(outages, now, off_b, on_a)
    global _SCHED
    _SCHED = sched_line(outages, now)
    ff = cfg.get("force_allow_from")                # світло дали раніше за графік: тримаємо вимкненим до ff (+15 хв), далі дозвіл
    if cut and ff and now < datetime.fromisoformat(ff) and cfg.get("force_allow_until"):
        cut = (cut[0], cut[1], datetime.fromisoformat(ff))
    fa = cfg.get("force_allow_until")               # ручний дозвіл: світло є раніше за графік
    if cut and fa and now < datetime.fromisoformat(fa) and not (ff and now < datetime.fromisoformat(ff)):
        print(f"Ручний дозвіл до {fa}: графік ігнорую, розетки не вимикаю.")
        cut = None
    fc = cfg.get("force_cut_until")                 # ручне відключення: світла нема раніше за графік
    if fc and now < datetime.fromisoformat(fc):
        print(f"Ручне відключення до {fc}: вимикаю як під час відключення.")
        cut = ("manual:" + fc, datetime.fromisoformat(fc))
    cmd = poll_cmd(state) if not dry else None
    if cmd == "off":
        state["panic_until"] = (now + timedelta(hours=3)).isoformat()
        print("КНОПКА: вимкнути все на 3 год.")
        notify("⛔ Кнопка натиснута: усе вимкнено на 3 год (крім холодильника)")
    elif cmd == "on":
        state["panic_until"] = None
        print("КНОПКА: дозволити знову.")
        notify("✅ Кнопка: обмеження знято, далі працюю за графіком")
    if cmd in ("off", "on"):
        # кнопка = явна команда: ручний режим скидається, далі розетки знову за графіком (або «вимкнути все»)
        for dv in state["devices"].values():
            if dv.pop("manual", None) is not None:
                dv["restored"] = False
                dv["tries"], dv["last_try"], dv["cut_id"] = 0, None, dv.get("cut_id") or "reset"
            for k in ("last_cmd", "last_cmd_at", "confirmed", "man_warned"):
                dv.pop(k, None)
    pu = state.get("panic_until")
    if pu and now < datetime.fromisoformat(pu):
        cut = ("panic:" + pu, datetime.fromisoformat(pu))
    def _save():
        with open(state_path, "w", encoding="utf-8") as f:
            json.dump(state, f, ensure_ascii=False, indent=1)
    qb = state.get("quota_block_until")
    if not dry and qb and now < datetime.fromisoformat(qb):
        print(f"Ліміт Tuya вичерпано — не чіпаю хмару до {qb}.")
        _save(); return 0
    busy = True
    # економія викликів Tuya: вдалині від переходів світла/вимкнення — раз на 10 хв; біля переходів — раз на 2 хв
    if not dry and cmd is None and not (pu and now < datetime.fromisoformat(pu)):
        edges = [s0 - off_b for s0, e0 in outages] + [e0 + on_a for s0, e0 in outages]
        busy = any(abs((now - x).total_seconds()) <= 20 * 60 for x in edges)
        busy = busy or any(v.get("cut_id") and not v.get("restored") for v in state["devices"].values() if not cut)
        gap_s = 300 if busy else 7200
        lf = state.get("last_full")
        if lf and (now - datetime.fromisoformat(lf)).total_seconds() < gap_s - 20:
            print(f"[{now.isoformat()}] тихо ({'біля переходу' if busy else 'далеко від переходів'}), хмару не смикаю")
            _save(); return 0
    state["last_full"] = now.isoformat()
    # у «тихий» час питаємо хмару лише про прилади з auto_on; решту — біля переходів (економія безкоштовного ліміту Tuya)
    full_poll = busy
    SKIP = "skip"
    sts = {}
    for d in cfg["devices"]:
        if not full_poll and not d.get("auto_on"):
            sts[d["id"]] = SKIP
            continue
        sts[d["id"]] = cloud.status(d["id"])
        if getattr(cloud, "quota_hit", False):
            break
    for d in cfg["devices"]:
        sts.setdefault(d["id"], None)
    if not dry and getattr(cloud, "quota_hit", False):
        state["quota_block_until"] = (now + timedelta(minutes=60)).isoformat()
        if not state.get("quota_notified"):
            state["quota_notified"] = True
            notify("⚠️ Tuya: безкоштовний ліміт викликів вичерпано, розетками керувати не можу. Треба продовжити Trial у Tuya IoT (Cloud → IoT Core → Extend)", buttons=False)
        print("Ліміт Tuya вичерпано: пауза на годину.")
        _save(); return 0
    state["quota_notified"] = False
    g = grid_update(state, {k: v for k, v in sts.items() if v != SKIP}, cfg, now)
    use_v = cfg.get("use_voltage", True)           # false = рішення лише за графіком
    if use_v and cut and g.get("on_since") and not str(cut[0]).startswith(("manual:", "panic:")):
        since = datetime.fromisoformat(g["on_since"])
        for so, eo in outages:
            if so <= now < eo and since >= so and now - since >= on_a:
                print(f"Напруга показує, що світло є з {since:%H:%M} (графік ще каже «відключення») — вважаю, що світло є.")
                cut = None
                break
    # друга перевірка: за графіком світло є, а напруга каже «станція» -> світла нема, бойлери не працюють
    fa_on = bool(fa and now < datetime.fromisoformat(fa))
    if fa_on or not use_v:
        state["vcut"] = None
        g["no_grid"] = False
    if use_v and cut is None and not fa_on and not (fc and now < datetime.fromisoformat(fc)):
        if g.get("no_grid"):
            state["vcut"] = g.get("no_grid_since") or now.isoformat()
        if state.get("vcut"):
            since_ok = datetime.fromisoformat(g["on_since"]) if g.get("on_since") else None
            if g.get("no_grid") or not since_ok or now - since_ok < on_a:
                print(f"Напруга каже, що світла нема (з {state['vcut'][11:16]}) — вимикаю попри графік.")
                cut = ("volt:" + state["vcut"], now)
            else:
                state["vcut"] = None
    if os.environ.get("NTFY_TOPIC", "").strip() and not state.get("ntfy_hello") and not dry:
        notify("✅ Робот бойлера підключений: сповіщення про вмикання/вимикання працюють")
        state["ntfy_hello"] = True
    if os.environ.get("NTFY_TOPIC", "").strip() and not state.get("btn_hello") and not dry:
        notify("🔘 Кнопки керування: «Вимкнути все» (крім холодильника) і «Дозволити знову». Вони є в кожному сповіщенні.")
        state["btn_hello"] = True
    phase = "CUT" if cut else "ALLOW"
    print(f"[{now.isoformat()}] графік: {src}, на сьогодні дані фактичні: {have_today}, режим: {phase}")
    if not have_today:
        print("!! У джерела немає даних на сьогодні — беру тижневий шаблон.")

    rows, summary = [], []
    restored_now, per_run = 0, cfg.get("restore_per_run", 2)   # вмикаємо не всі одразу — щоб не було стрибка навантаження
    for dev in cfg["devices"]:
        did, name, controlled = dev["id"], dev["name"], dev.get("control", False)
        ds = state["devices"].setdefault(did, {})
        st = sts[did]
        if st == SKIP:
            continue
        if st is None:
            rows.append([now.isoformat(), did, name, "offline", "", "", "", ""])
            summary.append(f"{name}: НЕ НА ЗВ'ЯЗКУ")
            if cut and controlled and dev.get("force_off") and not ds.get("manual"):
                ok = _sw(cloud, ds, did, "switch_1", False, now)
                print(f"  {name}: офлайн, але шлю вимкнення ({'ok' if ok else 'ПОМИЛКА'})")
            continue
        code = switch_code(st)
        is_on = bool(st.get(code)) if code else None
        pw = st.get("cur_power"); vol = st.get("cur_voltage"); cur = st.get("cur_current"); ele = st.get("add_ele")
        rows.append([now.isoformat(), did, name, "on" if is_on else "off",
                     "" if pw is None else round(pw / 10, 1),
                     "" if vol is None else round(vol / 10, 1),
                     "" if cur is None else cur,
                     "" if ele is None else round(ele / 1000, 3)])
        summary.append(f"{name}: {'ON' if is_on else 'off'}" + ("" if pw is None else f" {round(pw/10,1)} Вт"))
        if not controlled or code is None:
            continue

        # одноразово: «стан після появи живлення» = вимкнено
        if cfg.get("set_relay_status_off") and not ds.get("relay_done"):
            if "relay_status" not in st:
                ds["relay_done"] = True
            elif st["relay_status"] == "off" or cloud.command(did, "relay_status", "off"):
                ds["relay_done"] = True
                print(f"  {name}: relay_status -> off")

        # РУЧНЕ втручання важливіше за графік: якщо розетку перемкнули не ми — більше її не чіпаємо, лише повідомляємо
        man = ds.get("manual")
        exp = _expected(ds, now)
        prev_on, ds["prev_on"] = ds.get("prev_on"), bool(is_on)
        if man is None and cut and is_on and prev_on is False and ds.get("last_cmd") is not True:
            tg = ds.get("cd_target")
            timer_due = bool(ds.get("cd_pending") and tg and abs(now - datetime.fromisoformat(tg)) <= timedelta(minutes=6))
            if not timer_due:                           # була вимкнена, світла нема, ми її не вмикали -> це руки
                man = ds["manual"] = {"on": True, "since": now.isoformat()}
                if ds.get("cd_pending"):
                    cloud.command(did, "countdown_1", 0)
                    ds["cd_pending"], ds["cd_target"] = False, None
                ds["man_warned"] = cut[0]
                notify(f"✋ {name}: помічено РУЧНЕ втручання (увімкнено вручну). Світла нема, тож вона НЕ вимкнеться сама. "
                       f"Більше цю розетку не чіпаю — лишається як ти поставив. Повернути під графік: кнопка «Дозволити знову».")
        if man is None and exp is not None:
            if is_on == exp:
                ds["confirmed"] = True
            elif ds.get("confirmed") and ds.get("last_cmd_at") and now - datetime.fromisoformat(ds["last_cmd_at"]) >= timedelta(minutes=2):
                man = ds["manual"] = {"on": bool(is_on), "since": now.isoformat()}
                if ds.get("cd_pending"):                 # скасувати таймер у розетці, щоб він не перебив ручне рішення
                    cloud.command(did, "countdown_1", 0)
                    ds["cd_pending"], ds["cd_target"] = False, None
                extra = " Світла нема, тож вона НЕ вимкнеться сама." if (cut and is_on) else ""
                if cut and is_on:
                    ds["man_warned"] = cut[0]
                notify(f"✋ {name}: помічено РУЧНЕ втручання ({'увімкнено' if is_on else 'вимкнено'} вручну). "
                       f"Більше цю розетку не чіпаю — лишається як ти поставив.{extra} "
                       f"Повернути під графік: кнопка «Дозволити знову».")
        if man is not None:
            man["on"] = bool(is_on)
            summary[-1] += " [РУЧНИЙ РЕЖИМ]"
            if cut and is_on and ds.get("man_warned") != cut[0]:
                ds["man_warned"] = cut[0]
                notify(f"⚠️ {name}: світла нема, а розетка увімкнена вручну — НЕ вимикаю (ручний режим). "
                       f"Вимкни руками або натисни «Дозволити знову».")
            continue

        if cut:
            cid = cut[0]
            if ds.get("cut_id") != cid:           # нове вікно відключення
                ds.update(cut_id=cid, was_on=bool(is_on or dev.get("auto_on")), restored=False, tries=0, last_try=None)
            cd_at = ds.get("cd_at")
            cd_fresh = bool(cd_at) and (now - datetime.fromisoformat(cd_at)) < timedelta(minutes=30) and ds.get("cd_kind") == "on"
            sent_off = False
            if is_on or (dev.get("force_off") and not cd_fresh):
                sent_off = True
                ok = _sw(cloud, ds, did, code, False, now)
                print(f"  {name}: вимикаю ({'ok' if ok else 'ПОМИЛКА'})")
                if is_on and ok:
                    notify(f"🔴 {name}: ВИМКНЕНО роботом")
                if is_on and not ok and ds.get("fail_notified") != cid:
                    notify(f"⚠️ {name}: НЕ ВДАЛОСЯ вимкнути (немає зв'язку з розеткою). Вимкни руками!")
                    ds["fail_notified"] = cid
                ds["restored"] = False
            if dev.get("auto_on"):
                # «будильник» ПРЯМО В РОЗЕТЦІ: countdown_1 сам увімкне її о потрібний час, навіть якщо хмара/Wi-Fi підведуть
                tgt = cut[-1] + timedelta(minutes=dev.get("restore_offset_min", 0))
                secs = int((tgt - now).total_seconds())
                if 0 < secs <= 86400 and (sent_off or not cd_fresh or ds.get("cd_target") != tgt.isoformat()):
                    if cloud.command(did, "countdown_1", secs):
                        ds["cd_at"] = now.isoformat()
                        if ds.get("cd_target") != tgt.isoformat():
                            ds["cd_target"] = tgt.isoformat()
                            notify(f"⏰ {name}: розетка сама ввімкнеться о {tgt.strftime('%H:%M')}", buttons=False)
                        ds["cd_pending"], ds["cd_kind"] = True, "on"
                    else:
                        print(f"  {name}: countdown НЕ встановлено")
        else:
            if ds.get("cd_pending") and ds.get("cd_kind", "on") == "on" and is_on:   # увімкнена — скасувати відлік вмикання
                if cloud.command(did, "countdown_1", 0):
                    ds["cd_pending"] = False
                    ds["cd_target"] = None
                    ds["last_cmd"], ds["last_cmd_at"], ds["confirmed"] = True, now.isoformat(), True   # увімкнула сама розетка за таймером
            if dev.get("auto_on"):
                # «будильник на вимкнення» в розетці: сама вимкнеться за off_before_min до наступного відключення
                nxt = [s0 - off_b for s0, e0 in outages if s0 - off_b > now]
                if is_on and nxt:
                    tgt = min(nxt)
                    secs = int((tgt - now).total_seconds())
                    if 0 < secs <= 86400 and cloud.command(did, "countdown_1", secs):
                        if ds.get("cd_target") != tgt.isoformat():
                            ds["cd_target"] = tgt.isoformat()
                            notify(f"⏰ {name}: розетка сама вимкнеться о {tgt.strftime('%d.%m %H:%M')}", buttons=False)
                        ds["cd_pending"], ds["cd_kind"] = True, "off"
                elif not is_on and ds.get("cd_pending") and ds.get("cd_kind") == "off":
                    if cloud.command(did, "countdown_1", 0):     # вимкнулась (таймером) — відлік закрити
                        ds["cd_pending"], ds["cd_target"] = False, None
                        ds["last_cmd"], ds["last_cmd_at"], ds["confirmed"] = False, now.isoformat(), True
            if ds.get("cut_id") and not ds.get("restored"):
                if ds.get("was_on") or dev.get("auto_on"):
                    # вмикаємо й ПЕРЕВІРЯЄМО: команда могла загубитись (слабкий Wi-Fi), тому повторюємо, поки хмара не покаже «вкл»
                    first = not ds.get("tries")
                    lt = ds.get("last_try")
                    if not first and lt and now - datetime.fromisoformat(lt) < timedelta(minutes=2):
                        continue
                    if first:
                        lr = state.get("last_restore")
                        gap = timedelta(minutes=cfg.get("restore_gap_min", 0))
                        if restored_now >= per_run or (lr and now - datetime.fromisoformat(lr) < gap):
                            continue                   # наступним запуском
                        restored_now += 1
                        state["last_restore"] = now.isoformat()
                    elif is_on and ds.get("tries", 0) >= 1:
                        ds["restored"] = True          # підтверджено: хмара показує «вкл»
                        continue
                    if ds.get("tries", 0) >= 8:
                        ds["restored"] = True
                        notify(f"⚠️ {name}: НЕ ВДАЛОСЯ увімкнути після 8 спроб (немає зв'язку з розеткою)")
                        continue
                    ds["tries"] = ds.get("tries", 0) + 1
                    ds["last_try"] = now.isoformat()
                    ok = _sw(cloud, ds, did, code, True, now)
                    print(f"  {name}: вмикаю після відключення, спроба {ds['tries']} ({'ok' if ok else 'ПОМИЛКА'})")
                    if first and ok:
                        notify(f"🟢 {name}: УВІМКНЕНО роботом після світла")
                else:
                    ds["restored"] = True

    # лог навантаження
    log_path = os.path.join(state_dir, "load_log.csv")
    ll = state.get("last_log")
    if not ll or now - datetime.fromisoformat(ll) >= timedelta(seconds=cfg.get("log_every_sec", 240)):
        new = not os.path.exists(log_path)
        with open(log_path, "a", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            if new:
                w.writerow(["time", "device_id", "name", "switch", "power_w", "voltage_v", "current_ma", "energy_kwh"])
            w.writerows(rows)
        state["last_log"] = now.isoformat()
    with open(state_path, "w", encoding="utf-8") as f:
        json.dump(state, f, ensure_ascii=False, indent=1)
    line = f"{now.astimezone(KYIV):%H:%M} {phase} | " + "; ".join(summary)
    print(line)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
            f.write(line + "\n\n")
    return 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--now")
    ap.add_argument("--state-dir", default=os.path.join(HERE, "state"))
    ap.add_argument("--show-outages", action="store_true")
    a = ap.parse_args()
    cfg = load_config()
    if cfg.get("enabled") is False:
        print("Робота вимкнено (керує застосунок GridGuard). Хмару Tuya не чіпаю.")
        return
    now = datetime.fromisoformat(a.now) if a.now else datetime.now(KYIV)
    if a.show_outages:
        data, _ = fetch_schedule(a.state_dir)
        outs, _ = build_outages(data, cfg["queue"], now)
        for s, e in outs:
            print(f"{s:%d.%m %H:%M} – {e:%d.%m %H:%M}")
        return 0
    if a.dry_run:
        cloud = DryCloud(cfg["devices"])
    else:
        cloud = TuyaCloud(os.environ.get("TUYA_REGION", "eu"), os.environ["TUYA_ACCESS_ID"],
                          os.environ["TUYA_ACCESS_SECRET"], cfg["devices"][0]["id"])
    return run(now, a.state_dir, cloud, cfg, dry=a.dry_run)


if __name__ == "__main__":
    sys.exit(main())
