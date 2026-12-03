# -*- coding: utf-8 -*-
"""
detector.py - Convierte las señales de caracteristicas.py en una lista de rallies.

Pasos:
  1. construir_matriz(): normaliza cada señal dentro del propio vídeo (así da igual
     la resolución, la distancia de la cámara o el volumen) y calcula estadísticas
     en ventanas de 1, 3 y 8 s, más el contexto "antes" y "después".
  2. Un clasificador (árboles de gradiente) da la probabilidad de "rally" en
     cada décima de segundo. Se entrena con tus ediciones (verdad_*.csv).
  3. postprocesar(): suavizado, umbral con histéresis, unión de huecos cortos,
     descarte de tramos cortos/largos y márgenes.
  4. (opcional) afinar los límites con el silbato.
"""
import numpy as np
from scipy.ndimage import maximum_filter1d, uniform_filter1d

FPS = 10

# Grupos de señales. Cada modo usa una combinación distinta.
SENALES_MOVIMIENTO = ["mov_frac", "mov_media", "flujo_med", "flujo_p95", "blobs_alto",
                      "blobs_todos", "personas_mov", "disp_x",
                      "mov_zona", "celdas_activas", "celda_max", "zona_central", "celdas"]
SENALES_AUDIO_GENERAL = ["rms_db", "golpes"]          # no dependen del árbitro
SENALES_SILBATO = ["pitido"]


# ----------------------------------------------------------------------------
# Silbato
# ----------------------------------------------------------------------------
def detectar_pitidos(datos, cfg_silbato):
    """Lista de (inicio, fin) de pitidos: tonalidad alta durante un tiempo mínimo."""
    ton = datos["silbato"]
    mask = ton > cfg_silbato["tonalidad"]
    d = np.diff(np.concatenate([[0], mask.astype(int), [0]]))
    ini, fin = np.where(d == 1)[0], np.where(d == -1)[0]
    # A 10 muestras/s una muestra son 0.1 s; la tonalidad es el máximo de la
    # décima, así que una muestra ya implica un pitido de al menos ~0.05 s.
    min_m = max(1, int(round(cfg_silbato["duracion_minima"] * FPS)))
    return [(a / FPS, b / FPS) for a, b in zip(ini, fin) if b - a >= min_m]


def hay_silbato(datos, cfg_silbato):
    """Modo auto: ¿hay suficientes pitidos para considerar que hay árbitro?"""
    p = detectar_pitidos(datos, cfg_silbato)
    minutos = len(datos["t"]) / FPS / 60
    return len(p) / max(minutos, 1e-6) >= cfg_silbato["pitidos_por_minuto"], len(p)


# ----------------------------------------------------------------------------
# Matriz de características
# ----------------------------------------------------------------------------
def _normalizar(x):
    """Escala robusta dentro del vídeo: 0 = mediana, 1 = rango p10-p90."""
    p10, p50, p90 = np.percentile(x, [10, 50, 90])
    return (x - p50) / (p90 - p10 + 1e-6)


def senales_derivadas(datos):
    """Señales calculadas a partir del mapa de celdas 8x6."""
    cel = datos["celdas"].astype(np.float32)          # (n, filas, columnas)
    n = cel.shape[0]
    plano = cel.reshape(n, -1)
    # Zona de pista estimada: celdas con actividad habitual (por encima de la
    # mediana de actividad media). Fuera quedan cielo, mar y espectadores quietos.
    act = plano.mean(axis=0)
    zona = act >= np.median(act)
    # Zona central-superior: filas 0-3 y columnas 2-5 de la rejilla 6x8.
    # Al encuadrar la pista centrada, ahí están la red, la pista contraria y el
    # balón en el aire; en los 3 vídeos de prueba es la zona que mejor distingue
    # rally de tiempo muerto (lo de cerca de la cámara apenas aporta).
    norm = (plano - np.median(plano, axis=0)) / (np.percentile(plano, 90, axis=0) + 1e-4)
    central = norm.reshape(n, *cel.shape[1:])[:, 0:4, 2:6].reshape(n, -1).mean(axis=1)
    return {
        "zona_central": central.astype(np.float32),
        "mov_zona": plano[:, zona].mean(axis=1),
        # Nº de celdas con algo de movimiento: en un rally se mueven los 4 a la vez
        "celdas_activas": (plano > 0.02).sum(axis=1).astype(np.float32),
        "celda_max": plano.max(axis=1),
    }


def construir_matriz(datos, senales):
    """Devuelve (X, nombres). X tiene una fila por décima de segundo."""
    base = dict(datos)
    base.update(senales_derivadas(datos))
    if "pitido" in senales:
        # Señal binaria de pitido "limpio" (tonalidad alta)
        base["pitido"] = (datos["silbato"] > 0.35).astype(np.float32)
    cols, nombres = [], []
    if "celdas" in senales:
        # Movimiento de cada celda de la rejilla, normalizado dentro del vídeo
        # y suavizado a 1 s y 4 s. Permite al modelo aprender QUÉ zonas importan.
        cel = datos["celdas"].astype(np.float32).reshape(len(datos["t"]), -1)
        cel = (cel - np.median(cel, axis=0)) / (np.percentile(cel, 90, axis=0) + 1e-4)
        for w in (1, 4):
            m = uniform_filter1d(cel, w * FPS, axis=0, mode="nearest")
            cols.extend(m.T); nombres += [f"celda{j}_m{w}" for j in range(cel.shape[1])]
        senales = [s for s in senales if s != "celdas"]
    for s in senales:
        x = base[s].astype(np.float32)
        if s != "pitido":
            x = _normalizar(x)
        for w in (1, 3, 8):                       # ventanas centradas
            k = w * FPS
            cols.append(uniform_filter1d(x, k, mode="nearest")); nombres.append(f"{s}_m{w}")
            cols.append(maximum_filter1d(x, k, mode="nearest")); nombres.append(f"{s}_x{w}")
        # Contexto: media de los 4 s anteriores y de los 4 s siguientes
        k = 4 * FPS
        m = uniform_filter1d(x, k, mode="nearest")
        cols.append(np.roll(m, k // 2)); nombres.append(f"{s}_antes4")
        cols.append(np.roll(m, -k // 2)); nombres.append(f"{s}_despues4")
        # Contexto largo (¿estamos en una zona de mucha actividad? p.ej. calentamiento)
        cols.append(uniform_filter1d(x, 60 * FPS, mode="nearest")); nombres.append(f"{s}_m60")
    return np.column_stack(cols).astype(np.float32), nombres


def senales_de_modo(modo, audio_general=True):
    s = list(SENALES_MOVIMIENTO)
    if audio_general:
        s += SENALES_AUDIO_GENERAL
    if modo == "con-silbato":
        s += SENALES_SILBATO
    return s


# ----------------------------------------------------------------------------
# Adaptación a cada vídeo (sin necesitar su verdad)
# ----------------------------------------------------------------------------
def adaptar(prob, X, metodo="auto-entrenamiento", semilla=0):
    """Cada cámara/playa es distinta: el modelo general ordena bien los instantes
    (rally > tiempo muerto) pero su escala de probabilidad varía entre vídeos.

    'reescalar'          divide la probabilidad por su percentil 97 en el vídeo.
    'auto-entrenamiento' además toma los instantes más claros del propio vídeo
                         (muy probable rally / muy probable pausa) como ejemplos
                         y entrena un modelo específico para ESTA cámara; el
                         resultado final es la media de ambos modelos.
    """
    if metodo == "ninguno":
        return prob
    p = np.clip(prob / (np.percentile(prob, 97) + 1e-6), 0, 1)
    if metodo == "reescalar":
        return p
    from sklearn.ensemble import HistGradientBoostingClassifier
    ps = uniform_filter1d(p, 2 * FPS, mode="nearest")
    pos = ps >= np.percentile(ps, 85)
    neg = ps <= np.percentile(ps, 50)
    idx = np.nonzero(pos | neg)[0]
    m = HistGradientBoostingClassifier(max_iter=150, learning_rate=0.05, max_leaf_nodes=15,
                                       min_samples_leaf=50, l2_regularization=1.0,
                                       random_state=semilla)
    m.fit(X[idx], pos[idx].astype(int))
    p2 = m.predict_proba(X)[:, 1]
    return 0.5 * (p + p2)


# ----------------------------------------------------------------------------
# Etiquetas (para entrenar/evaluar)
# ----------------------------------------------------------------------------
def etiquetas(n, rallies):
    y = np.zeros(n, dtype=np.int8)
    for a, b in rallies:
        y[int(a * FPS):int(np.ceil(b * FPS))] = 1
    return y


# ----------------------------------------------------------------------------
# Postproceso
# ----------------------------------------------------------------------------
def postprocesar(prob, cfg_det, cfg_marg, duracion_total):
    """De probabilidad por décima de segundo a lista de (inicio, fin)."""
    return aplicar_margenes(tramos_candidatos(prob, cfg_det), cfg_marg, duracion_total)


def tramos_candidatos(prob, cfg_det):
    """Suavizado, histéresis, unión de huecos y filtro de duración (sin márgenes)."""
    k = max(1, int(round(cfg_det["suavizado"] * FPS)))
    p = uniform_filter1d(prob, k, mode="nearest")
    alto, bajo = cfg_det["umbral"], cfg_det["umbral_continuar"]
    # Umbral con histéresis: se activa por encima de 'alto' y se mantiene
    # mientras no baje de 'bajo'. Se extiende cada tramo hacia ambos lados.
    activo = p >= bajo
    semilla = p >= alto
    tramos = []
    d = np.diff(np.concatenate([[0], activo.astype(int), [0]]))
    for a, b in zip(np.where(d == 1)[0], np.where(d == -1)[0]):
        if semilla[a:b].any():
            tramos.append([a / FPS, b / FPS])
    # Unir huecos cortos
    unidos = []
    for t in tramos:
        if unidos and t[0] - unidos[-1][1] < cfg_det["unir_huecos"]:
            unidos[-1][1] = t[1]
        else:
            unidos.append(t)
    # Filtrar por duración
    res = [t for t in unidos if cfg_det["duracion_minima"] <= t[1] - t[0] <= cfg_det["duracion_maxima"]]
    return [tuple(t) for t in res]


def aplicar_margenes(tramos, cfg_marg, duracion_total):
    """Añade los márgenes sin salirse del vídeo; une los tramos que se solapen."""
    res = [[max(0.0, a - cfg_marg["antes"]), min(duracion_total, b + cfg_marg["despues"])]
           for a, b in tramos]
    final = []
    for t in res:
        if final and t[0] <= final[-1][1]:
            final[-1][1] = max(final[-1][1], t[1])
        else:
            final.append(t)
    return [tuple(t) for t in final]


def afinar_con_silbato(rallies, pitidos, cfg_s):
    """Recoloca inicio/fin usando los pitidos cercanos (si está activado)."""
    if not pitidos:
        return rallies
    ini_p = np.array([p[0] for p in pitidos])
    fin_p = np.array([p[1] for p in pitidos])
    salida = []
    for a, b in rallies:
        na, nb = a, b
        if cfg_s["afinar_inicio"]:
            # Pitido que autoriza el saque: el último antes del inicio
            c = np.where((fin_p >= a - cfg_s["buscar_inicio_antes"]) &
                         (fin_p <= a + cfg_s["buscar_inicio_despues"]))[0]
            if len(c):
                na = fin_p[c[-1]] + cfg_s["desfase_inicio"]
        if cfg_s["afinar_fin"]:
            # Pitido de fin de punto: el primero cerca del fin detectado
            c = np.where((ini_p >= b - cfg_s["buscar_fin_antes"]) &
                         (ini_p <= b + cfg_s["buscar_fin_despues"]))[0]
            if len(c):
                nb = ini_p[c[0]] + cfg_s["desfase_fin"]
        if nb - na >= 1.0:
            salida.append((na, nb))
        else:
            salida.append((a, b))
    return salida


# ----------------------------------------------------------------------------
# Segunda revisión de cada tramo
# ----------------------------------------------------------------------------
# El clasificador decide décima a décima; algunos tramos que supera no son
# rallies (p. ej. pasarse el balón al otro campo para sacar). La revisión mira
# cada tramo COMPLETO (duración, golpes, movimiento medio y máximo, huecos con
# los vecinos...) con un segundo modelo entrenado con las ediciones a mano.
SENALES_REVISION = ["zona_central", "mov_zona", "flujo_p95", "blobs_alto", "personas_mov",
                    "disp_x", "celdas_activas", "rms_db", "mov_frac", "flujo_med"]


def caracteristicas_tramos(datos, prob, tramos):
    """Una fila de características por tramo (sin márgenes)."""
    base = dict(datos)
    base.update(senales_derivadas(datos))
    nz = {s: _normalizar(base[s].astype(np.float32)) for s in SENALES_REVISION}
    filas = []
    for j, (a, b) in enumerate(tramos):
        i0 = int(a * FPS)
        i1 = max(int(b * FPS), i0 + 1)
        seg = prob[i0:i1]
        g = datos["golpes"][i0:i1].sum()
        hueco_antes = a - tramos[j - 1][1] if j else 60.0
        hueco_despues = tramos[j + 1][0] - b if j + 1 < len(tramos) else 60.0
        f = [b - a, np.log(b - a), seg.mean(), seg.max(), (seg > 0.8).mean(), g, g / (b - a),
             min(hueco_antes, 60.0), min(hueco_despues, 60.0)]
        for s in SENALES_REVISION:
            f += [nz[s][i0:i1].mean(), nz[s][i0:i1].max()]
        filas.append(f)
    return np.array(filas, dtype=np.float64).reshape(len(tramos), -1)


def revisar(datos, prob, tramos, revisor, corte, confianza_max=0.6):
    """Segunda revisión de los tramos dudosos (confianza media < confianza_max):
    se descartan si el revisor les da una puntuación menor que 'corte'.
    Los tramos con confianza alta no se tocan: con pocos partidos de ejemplo, el
    revisor no es fiable para quitar tramos claros (podría quitar un ace, que se
    parece mucho a pasarse el balón).
    Devuelve (tramos que se quedan, puntuación de cada tramo; 1.0 = no revisado)."""
    if not tramos or revisor is None:
        return list(tramos), [1.0] * len(tramos)
    X = caracteristicas_tramos(datos, prob, tramos)
    q = revisor.predict_proba(X)[:, 1]
    dudoso = X[:, 2] < confianza_max          # columna 2 = confianza media del tramo
    q = np.where(dudoso, q, 1.0)
    return [t for t, s in zip(tramos, q) if s >= corte], [float(s) for s in q]
