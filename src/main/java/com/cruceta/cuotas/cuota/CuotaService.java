package com.cruceta.cuotas.cuota;

import com.cruceta.cuotas.auth.Sesion;
import com.cruceta.cuotas.comun.ApiException;
import com.cruceta.cuotas.comun.Datos;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * Logica de cuotas de mantenimiento.
 * Cada mes el administrador registra cuanto gasto el edificio por concepto
 * (vigilancia, limpieza, agua, luz...) y ese gasto se reparte entre los
 * departamentos activos -> se genera una CUOTA por departamento con su DETALLE_CUOTA.
 */
@Service
public class CuotaService {

    /** Vista de cuota con totales calculados (monto_total = suma del detalle) y clasificación de deuda. */
    static final String VISTA_CUOTA = """
            SELECT x.*, 
                   (x.monto_total - x.monto_pagado) AS saldo,
                   CASE 
                       WHEN (x.monto_total - x.monto_pagado) <= 0 THEN 'PAGADA'
                       WHEN x.dias_atraso > 30 THEN 'MOROSO'
                       WHEN x.dias_atraso > 0 THEN 'DEUDOR'
                       ELSE 'PENDIENTE'
                   END AS condicion_deuda
            FROM (
              SELECT c.id_cuota, c.id_unidad, CONCAT(un.bloque, ' - Dpto. ', un.numero_unidad) AS unidad, c.periodo,
                     DATE_FORMAT(c.fecha_emision, '%Y-%m-%d') AS fecha_emision,
                     DATE_FORMAT(c.fecha_vencimiento, '%Y-%m-%d') AS fecha_vencimiento,
                     GREATEST(DATEDIFF(CURDATE(), c.fecha_vencimiento), 0) AS dias_atraso,
                     c.estado_cuota,
                     (SELECT CONCAT(u.nombre, ' ', u.apellido) FROM usuario u
                       WHERE u.id_unidad = c.id_unidad AND u.id_rol = 2 AND u.estado_cuenta = 'ACTIVO' LIMIT 1) AS propietario,
                     COALESCE((SELECT SUM(d.monto_concepto) FROM detalle_cuota d WHERE d.id_cuota = c.id_cuota), 0) AS monto_total,
                     COALESCE((SELECT SUM(p.monto_pagado) FROM pago p WHERE p.id_cuota = c.id_cuota AND p.estado_pago = 'VALIDADO'), 0) AS monto_pagado,
                     COALESCE((SELECT SUM(p.monto_pagado) FROM pago p WHERE p.id_cuota = c.id_cuota AND p.estado_pago = 'EN_REVISION'), 0) AS monto_en_revision
              FROM cuota c JOIN unidad un ON un.id_unidad = c.id_unidad
            ) x
            """;

    private final JdbcTemplate jdbc;

    public CuotaService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ===================== RF-023 Detectar cuota vencida =====================
    /** Marca como VENCIDA las cuotas pendientes cuya fecha vencio y no tienen pago validado ni en revision. */
    public int detectarVencidas() {
        return jdbc.update("""
                UPDATE cuota c SET c.estado_cuota = 'VENCIDA'
                WHERE c.estado_cuota = 'PENDIENTE' AND c.fecha_vencimiento < CURDATE()
                  AND NOT EXISTS (SELECT 1 FROM pago p WHERE p.id_cuota = c.id_cuota
                                  AND p.estado_pago IN ('VALIDADO', 'EN_REVISION'))""");
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "America/Lima")
    public void tareaDetectarVencidas() {
        detectarVencidas();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void detectarAlIniciar() {
        detectarVencidas();
    }

    /** Recalcula el estado de la cuota segun lo pagado (se usa al validar/rechazar pagos). */
    public void actualizarEstado(int idCuota) {
        Map<String, Object> c = jdbc.queryForMap(VISTA_CUOTA + " WHERE x.id_cuota = ?", idCuota);
        BigDecimal saldo = (BigDecimal) c.get("saldo");
        String estado;
        if (saldo.signum() <= 0) estado = "PAGADA";
        else if (LocalDate.parse((String) c.get("fecha_vencimiento")).isBefore(LocalDate.now())
                && ((BigDecimal) c.get("monto_en_revision")).signum() == 0) estado = "VENCIDA";
        else estado = "PENDIENTE";
        jdbc.update("UPDATE cuota SET estado_cuota = ? WHERE id_cuota = ?", estado, idCuota);
    }

    // ===================== RF-012 Consultar cuota =====================
    public List<Map<String, Object>> listar(Sesion s, String periodo, String estado, Integer idUnidad) {
        StringBuilder sql = new StringBuilder(VISTA_CUOTA + " WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (!s.tieneAccesoGestion()) idUnidad = s.idUnidad() == null ? -1 : s.idUnidad();
        if (idUnidad != null) { sql.append(" AND x.id_unidad = ?"); params.add(idUnidad); }
        if (periodo != null && !periodo.isBlank()) { sql.append(" AND x.periodo = ?"); params.add(periodo); }
        if (estado != null && !estado.isBlank()) { sql.append(" AND x.estado_cuota = ?"); params.add(estado); }
        sql.append(" ORDER BY x.periodo DESC, x.unidad");
        return jdbc.queryForList(sql.toString(), params.toArray());
    }

    public Map<String, Object> obtener(Sesion s, int idCuota) {
        List<Map<String, Object>> l = jdbc.queryForList(VISTA_CUOTA + " WHERE x.id_cuota = ?", idCuota);
        if (l.isEmpty()) throw ApiException.noEncontrado("La cuota solicitada no existe.");
        Map<String, Object> cuota = new LinkedHashMap<>(l.get(0));
        if (!s.tieneAccesoGestion() && !Objects.equals(cuota.get("id_unidad"), s.idUnidad()))
            throw ApiException.prohibido("No puede consultar cuotas de otro departamento.");
        cuota.put("detalles", jdbc.queryForList("""
                SELECT d.id_concepto, k.nombre_concepto, k.tipo_concepto, d.monto_concepto
                FROM detalle_cuota d JOIN concepto_cobro k ON k.id_concepto = d.id_concepto
                WHERE d.id_cuota = ? ORDER BY d.id_concepto""", idCuota));
        cuota.put("pagos", jdbc.queryForList("""
                SELECT p.id_pago, DATE_FORMAT(p.fecha_pago, '%Y-%m-%d') AS fecha_pago, p.monto_pagado,
                       p.metodo_pago, p.nro_operacion, p.estado_pago
                FROM pago p WHERE p.id_cuota = ? ORDER BY p.fecha_pago""", idCuota));
        return cuota;
    }

    public List<String> periodos() {
        return jdbc.queryForList("SELECT DISTINCT periodo FROM cuota ORDER BY periodo DESC", String.class);
    }

    private static final Set<String> EXONERADOS_VIGILANCIA = Set.of("101", "301", "401", "402", "502");

    private boolean esVigilancia(String nombreConcepto) {
        return nombreConcepto != null && nombreConcepto.toLowerCase(Locale.ROOT).contains("vigilancia");
    }

    // ===================== RF-011 Calcular monto de cuota =====================
    public Map<String, Object> calcular(List<Map<String, Object>> gastos) {
        int unidades = unidadesActivas();
        if (unidades == 0) throw ApiException.validacion("No hay departamentos activos para repartir el gasto.");
        if (gastos == null || gastos.isEmpty())
            throw ApiException.validacion("Ingrese el gasto del mes de al menos un concepto.");

        int exoneradosActivos = exoneradosVigilanciaActivos();
        Set<Integer> vistos = new HashSet<>();
        List<Map<String, Object>> detalle = new ArrayList<>();
        BigDecimal totalEdificio = BigDecimal.ZERO, generalPorUnidad = BigDecimal.ZERO, vigilanciaPorUnidad = BigDecimal.ZERO;
        for (Map<String, Object> g : gastos) {
            Integer idConcepto = Datos.entero(g.get("id_concepto"));
            if (idConcepto == null) throw ApiException.validacion("Seleccione un concepto valido.");
            if (!vistos.add(idConcepto)) throw ApiException.validacion("Concepto repetido.");
            String nombre = jdbc.queryForObject("SELECT nombre_concepto FROM concepto_cobro WHERE id_concepto = ?", String.class, idConcepto);
            // Flujo alternativo: "si falta un valor necesario para el calculo, informa el dato faltante"
            BigDecimal gasto = Datos.monto(g.get("monto"), nombre);
            if (gasto.signum() < 0) throw ApiException.validacion("El gasto de " + nombre + " no puede ser negativo.");
            boolean vig = esVigilancia(nombre);
            int divisor = vig ? Math.max(1, unidades - exoneradosActivos) : unidades;
            BigDecimal parte = gasto.divide(BigDecimal.valueOf(divisor), 2, RoundingMode.HALF_UP);
            totalEdificio = totalEdificio.add(gasto);
            if (vig) vigilanciaPorUnidad = vigilanciaPorUnidad.add(parte);
            else generalPorUnidad = generalPorUnidad.add(parte);
            detalle.add(Map.of("id_concepto", idConcepto, "nombre_concepto", nombre, "gasto", gasto,
                    "por_unidad", parte, "es_vigilancia", vig));
        }
        if (totalEdificio.signum() == 0) throw ApiException.validacion("El gasto total del mes no puede ser cero.");
        // Redondeo al sol entero como en la hoja de compromisos (ej. S/. 104.70 -> S/. 105.00 + S/. 10.00 = S/. 115.00)
        BigDecimal baseRedondeada = generalPorUnidad.setScale(0, RoundingMode.CEILING).setScale(2, RoundingMode.HALF_UP);
        BigDecimal conVigilancia = baseRedondeada.add(vigilanciaPorUnidad);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("unidades", unidades);
        r.put("total_edificio", totalEdificio);
        r.put("monto_sin_vigilancia", baseRedondeada);
        r.put("monto_por_unidad", conVigilancia);
        r.put("detalle", detalle);
        return r;
    }

    // ===================== RF-010 Generar cuota mensual =====================
    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> generar(String periodo, String fechaVenc, List<Map<String, Object>> gastos) {
        if (periodo == null || !periodo.matches("\\d{4}-(0[1-9]|1[0-2])"))
            throw ApiException.validacion("Seleccione un periodo de cobro valido.");
        LocalDate venc = Datos.fecha(fechaVenc, "de vencimiento");
        if (venc.isBefore(LocalDate.parse(periodo + "-01")))
            throw ApiException.validacion("La fecha de vencimiento no puede ser anterior al inicio del periodo.");

        Map<String, Object> calculo = calcular(gastos);
        List<Map<String, Object>> unidades = jdbc.queryForList("SELECT id_unidad, numero_unidad FROM unidad WHERE estado = 'ACTIVA'");
        List<Map<String, Object>> detalle = (List<Map<String, Object>>) calculo.get("detalle");

        // Ajuste de centimos para que la suma de conceptos generales cuadre con la base redondeada (ej. S/. 105.00)
        BigDecimal sumaGen = detalle.stream().filter(d -> !Boolean.TRUE.equals(d.get("es_vigilancia")))
                .map(d -> (BigDecimal) d.get("por_unidad")).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal diferencia = ((BigDecimal) calculo.get("monto_sin_vigilancia")).subtract(sumaGen);

        int idxAjuste = -1;
        for (int i = 0; i < detalle.size(); i++) {
            if (!Boolean.TRUE.equals(detalle.get(i).get("es_vigilancia"))) idxAjuste = i;
        }

        int generadas = 0, omitidas = 0;
        for (Map<String, Object> u : unidades) {
            Integer idUnidad = ((Number) u.get("id_unidad")).intValue();
            String numUnidad = String.valueOf(u.get("numero_unidad"));
            boolean exoneradoVig = EXONERADOS_VIGILANCIA.contains(numUnidad);
            Integer existe = jdbc.queryForObject("SELECT COUNT(*) FROM cuota WHERE id_unidad = ? AND periodo = ?",
                    Integer.class, idUnidad, periodo);
            if (existe != null && existe > 0) { omitidas++; continue; } // evita duplicar
            jdbc.update("INSERT INTO cuota (id_unidad, periodo, fecha_emision, fecha_vencimiento, estado_cuota) VALUES (?,?,CURDATE(),?, 'PENDIENTE')",
                    idUnidad, periodo, venc);
            Integer idCuota = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class);
            for (int i = 0; i < detalle.size(); i++) {
                Map<String, Object> d = detalle.get(i);
                boolean vig = Boolean.TRUE.equals(d.get("es_vigilancia"));
                BigDecimal monto = (BigDecimal) d.get("por_unidad");
                if (vig && exoneradoVig) {
                    monto = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                } else if (!vig && i == idxAjuste) {
                    monto = monto.add(diferencia);
                }
                jdbc.update("INSERT INTO detalle_cuota (id_cuota, id_concepto, monto_concepto) VALUES (?,?,?)",
                        idCuota, d.get("id_concepto"), monto);
            }
            generadas++;
        }
        // Flujo alternativo: "si una unidad ya tiene una cuota para el periodo, el sistema evita duplicarla"
        if (generadas == 0)
            throw ApiException.validacion("Todas las unidades ya tienen una cuota generada para el periodo " + periodo + ".");

        // Registrar los gastos reales ingresados en gasto_mensual para rendicion de cuentas
        for (Map<String, Object> d : detalle) {
            jdbc.update("""
                    INSERT INTO gasto_mensual (periodo, id_concepto, monto) VALUES (?, ?, ?)
                    ON DUPLICATE KEY UPDATE monto = VALUES(monto)""",
                    periodo, d.get("id_concepto"), d.get("gasto"));
        }

        Map<String, Object> r = new LinkedHashMap<>(calculo);
        r.put("generadas", generadas);
        r.put("omitidas", omitidas);
        r.put("mensaje", "Se generaron " + generadas + " cuota(s) para el periodo " + periodo
                + " (S/. " + calculo.get("monto_por_unidad") + " con vigilancia / S/. " + calculo.get("monto_sin_vigilancia")
                + " sin vigilancia para dptos. 101, 301, 401, 402 y 502).");
        return r;
    }

    // ===================== Ajuste de concepto en cuotas de un periodo =====================
    @Transactional
    public Map<String, Object> ajustarConceptoEnPeriodo(int idConcepto, String nombreConcepto,
                                                        BigDecimal montoEdificio, String periodo) {
        if (periodo == null || !periodo.matches("\\d{4}-(0[1-9]|1[0-2])"))
            throw ApiException.validacion("Seleccione un periodo de cobro valido.");
        if (montoEdificio == null || montoEdificio.signum() < 0)
            throw ApiException.validacion("El monto del concepto no puede ser negativo.");

        List<Map<String, Object>> cuotasMes = jdbc.queryForList("""
                SELECT c.id_cuota, c.estado_cuota, un.numero_unidad,
                       COALESCE((SELECT SUM(p.monto_pagado) FROM pago p WHERE p.id_cuota = c.id_cuota AND p.estado_pago = 'VALIDADO'), 0) AS monto_pagado
                FROM cuota c
                JOIN unidad un ON un.id_unidad = c.id_unidad
                WHERE c.periodo = ?""", periodo);

        if (cuotasMes.isEmpty()) {
            return Map.of("periodo", periodo, "actualizadas", 0, "omitidas_pagadas", 0,
                    "monto_por_unidad", BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
        }

        int unidades = unidadesActivas();
        if (unidades == 0) throw ApiException.validacion("No hay departamentos activos para repartir el gasto.");
        boolean vig = esVigilancia(nombreConcepto);
        int exonerados = exoneradosVigilanciaActivos();
        int divisor = vig ? Math.max(1, unidades - exonerados) : unidades;
        BigDecimal porUnidad = montoEdificio.divide(BigDecimal.valueOf(divisor), 2, RoundingMode.HALF_UP);

        if (montoEdificio.signum() == 0) {
            jdbc.update("DELETE FROM gasto_mensual WHERE periodo = ? AND id_concepto = ?", periodo, idConcepto);
        } else {
            jdbc.update("""
                    INSERT INTO gasto_mensual (periodo, id_concepto, monto) VALUES (?, ?, ?)
                    ON DUPLICATE KEY UPDATE monto = VALUES(monto)""", periodo, idConcepto, montoEdificio);
        }

        int actualizadas = 0, omitidasPagadas = 0;
        for (Map<String, Object> q : cuotasMes) {
            int idCuota = ((Number) q.get("id_cuota")).intValue();
            String estado = String.valueOf(q.get("estado_cuota"));
            BigDecimal pagado = q.get("monto_pagado") instanceof BigDecimal bd
                    ? bd
                    : new BigDecimal(String.valueOf(q.get("monto_pagado")));
            if ("PAGADA".equals(estado) || pagado.signum() > 0) {
                omitidasPagadas++;
                continue;
            }
            String numUnidad = String.valueOf(q.get("numero_unidad"));
            BigDecimal montoUnidad = (vig && EXONERADOS_VIGILANCIA.contains(numUnidad))
                    ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                    : porUnidad;
            if (montoEdificio.signum() == 0) {
                jdbc.update("DELETE FROM detalle_cuota WHERE id_cuota = ? AND id_concepto = ?", idCuota, idConcepto);
            } else {
                jdbc.update("""
                        INSERT INTO detalle_cuota (id_cuota, id_concepto, monto_concepto) VALUES (?, ?, ?)
                        ON DUPLICATE KEY UPDATE monto_concepto = VALUES(monto_concepto)""",
                        idCuota, idConcepto, montoUnidad);
            }
            actualizarEstado(idCuota);
            actualizadas++;
        }

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("periodo", periodo);
        r.put("actualizadas", actualizadas);
        r.put("omitidas_pagadas", omitidasPagadas);
        r.put("monto_por_unidad", porUnidad);
        return r;
    }

    // ===================== RF-015 Editar cuota =====================
    @Transactional
    public Map<String, Object> editar(int idCuota, String fechaVenc, List<Map<String, Object>> detalles) {
        Map<String, Object> c = jdbc.queryForMap(VISTA_CUOTA + " WHERE x.id_cuota = ?", idCuota);
        // Flujo alternativo: "si la cuota ya esta cerrada o pagada, se restringe la edicion"
        if ("PAGADA".equals(c.get("estado_cuota")) || ((BigDecimal) c.get("monto_pagado")).signum() > 0)
            throw ApiException.validacion("La cuota ya esta pagada (o tiene pagos validados) y no se puede editar.");
        LocalDate venc = Datos.fecha(fechaVenc, "de vencimiento");
        jdbc.update("UPDATE cuota SET fecha_vencimiento = ? WHERE id_cuota = ?", venc, idCuota);
        if (detalles != null) {
            for (Map<String, Object> d : detalles) {
                BigDecimal m = Datos.monto(d.get("monto_concepto"), String.valueOf(d.get("nombre_concepto")));
                if (m.signum() < 0) throw ApiException.validacion("Los montos no pueden ser negativos.");
                jdbc.update("UPDATE detalle_cuota SET monto_concepto = ? WHERE id_cuota = ? AND id_concepto = ?",
                        m, idCuota, Datos.entero(d.get("id_concepto")));
            }
        }
        actualizarEstado(idCuota);
        return Map.of("mensaje", "Cuota actualizada correctamente.");
    }

    // ===================== RF-013 Consultar estado de cuenta =====================
    public Map<String, Object> estadoCuenta(Sesion s, Integer idUnidad) {
        if (!s.tieneAccesoGestion()) idUnidad = s.idUnidad();
        if (idUnidad == null) throw ApiException.validacion("Seleccione un departamento.");
        Map<String, Object> r = new LinkedHashMap<>(jdbc.queryForMap("""
                SELECT un.id_unidad, CONCAT(un.bloque, ' - Dpto. ', un.numero_unidad) AS unidad,
                       (SELECT CONCAT(u.nombre, ' ', u.apellido) FROM usuario u
                         WHERE u.id_unidad = un.id_unidad AND u.id_rol = 2 AND u.estado_cuenta = 'ACTIVO' LIMIT 1) AS propietario
                FROM unidad un WHERE un.id_unidad = ?""", idUnidad));
        List<Map<String, Object>> cuotas = jdbc.queryForList(VISTA_CUOTA + " WHERE x.id_unidad = ? ORDER BY x.periodo", idUnidad);
        BigDecimal cargos = BigDecimal.ZERO, abonos = BigDecimal.ZERO;
        for (Map<String, Object> c : cuotas) {
            cargos = cargos.add((BigDecimal) c.get("monto_total"));
            abonos = abonos.add((BigDecimal) c.get("monto_pagado"));
        }
        r.put("cuotas", cuotas);
        r.put("total_cargos", cargos);
        r.put("total_pagado", abonos);
        r.put("saldo_pendiente", cargos.subtract(abonos));
        return r;
    }

    // ===================== RF-024 Consultar morosidad (con filtro RF-042) =====================
    public List<Map<String, Object>> morosidad() {
        return morosidadFiltrada("VENCIDA");
    }

    public List<Map<String, Object>> morosidadFiltrada(String filtro) {
        String condicion;
        if ("PENDIENTE".equalsIgnoreCase(filtro)) {
            condicion = "v.estado_cuota = 'PENDIENTE'";
        } else if ("DEUDOR".equalsIgnoreCase(filtro)) {
            condicion = "v.estado_cuota = 'VENCIDA' AND v.dias_atraso <= 30 AND v.dias_atraso > 0";
        } else if ("MOROSO".equalsIgnoreCase(filtro)) {
            condicion = "v.estado_cuota = 'VENCIDA' AND v.dias_atraso > 30";
        } else if ("TODAS".equalsIgnoreCase(filtro)) {
            condicion = "v.estado_cuota IN ('VENCIDA', 'PENDIENTE')";
        } else {
            condicion = "v.estado_cuota = 'VENCIDA'";
        }
        return jdbc.queryForList("""
                SELECT v.*,
                       (SELECT u.telefono FROM usuario u WHERE u.id_unidad = v.id_unidad AND u.id_rol = 2 LIMIT 1) AS telefono
                FROM (""" + VISTA_CUOTA + ") v WHERE " + condicion + " ORDER BY v.dias_atraso DESC, v.unidad, v.periodo");
    }

    // ===================== Enviar recordatorio de cobro =====================
    public Map<String, Object> enviarRecordatorio(int idCuota) {
        return enviarRecordatorio(idCuota, null);
    }

    @Transactional
    public Map<String, Object> enviarRecordatorio(int idCuota, Integer idAdmin) {
        Map<String, Object> c = jdbc.queryForMap(VISTA_CUOTA + " WHERE x.id_cuota = ?", idCuota);
        if ("PAGADA".equals(c.get("estado_cuota"))) {
            throw ApiException.validacion("La cuota ya se encuentra pagada; no requiere recordatorio.");
        }
        int idUnidad = ((Number) c.get("id_unidad")).intValue();
        String unidad = (String) c.get("unidad");
        String prop = c.get("propietario") != null ? (String) c.get("propietario") : "Propietario";
        BigDecimal saldo = (BigDecimal) c.get("saldo");
        String periodo = (String) c.get("periodo");
        String fechaVenc = String.valueOf(c.get("fecha_vencimiento"));

        String titulo = "Recordatorio de pago — " + periodo;
        String mensaje = "La administracion le recuerda su cuota pendiente del periodo " + periodo
                + " por S/ " + saldo + " (vencimiento: " + fechaVenc + "). Por favor registre su pago.";
        registrarNotificacion(idUnidad, idCuota, "RECORDATORIO", titulo, mensaje, idAdmin);

        return Map.of("ok", true,
                "mensaje", "Recordatorio de cobro enviado a " + prop + " (" + unidad + ") por el periodo " + periodo + " (Saldo: S/ " + saldo + "). El propietario recibira la notificacion al ingresar.");
    }

    public Map<String, Object> recordatorioMasivo(String periodo) {
        return recordatorioMasivo(periodo, null);
    }

    @Transactional
    public Map<String, Object> recordatorioMasivo(String periodo, Integer idAdmin) {
        String sql = VISTA_CUOTA + " WHERE x.estado_cuota IN ('PENDIENTE', 'VENCIDA') AND x.saldo > 0";
        List<Object> p = new ArrayList<>();
        if (periodo != null && !periodo.isBlank()) {
            sql += " AND x.periodo = ?";
            p.add(periodo);
        }
        sql += " ORDER BY x.id_unidad, x.periodo ASC";
        List<Map<String, Object>> pendientes = jdbc.queryForList(sql, p.toArray());
        Map<Integer, List<Map<String, Object>>> porUnidad = new LinkedHashMap<>();
        for (Map<String, Object> c : pendientes) {
            porUnidad.computeIfAbsent(((Number) c.get("id_unidad")).intValue(), k -> new ArrayList<>()).add(c);
        }
        for (var entry : porUnidad.entrySet()) {
            List<Map<String, Object>> lista = entry.getValue();
            BigDecimal suma = lista.stream().map(x -> (BigDecimal) x.get("saldo")).reduce(BigDecimal.ZERO, BigDecimal::add);
            String periodosTxt = lista.stream().map(x -> String.valueOf(x.get("periodo"))).distinct().reduce((a, b) -> a + ", " + b).orElse("");
            int idCuotaRef = ((Number) lista.get(0).get("id_cuota")).intValue();
            String titulo = lista.size() == 1
                    ? "Recordatorio de pago — " + periodosTxt
                    : "Recordatorio de pago (" + lista.size() + " cuotas pendientes)";
            String mensaje = "La administracion le recuerda que tiene " + lista.size()
                    + " cuota(s) pendiente(s) (" + periodosTxt + ") por un saldo total de S/ " + suma
                    + ". Por favor regularice su pago.";
            registrarNotificacion(entry.getKey(), idCuotaRef, "RECORDATORIO", titulo, mensaje, idAdmin);
        }
        return Map.of("ok", true, "total_notificados", porUnidad.size(),
                "mensaje", "Se enviaron notificaciones de recordatorio a " + porUnidad.size() + " departamento(s) (" + pendientes.size() + " cuota(s) pendiente(s)).");
    }

    // ===================== Alertar morosidad =====================
    public Map<String, Object> alertarMorosidad(Integer idCuota) {
        return alertarMorosidad(idCuota, null);
    }

    @Transactional
    public Map<String, Object> alertarMorosidad(Integer idCuota, Integer idAdmin) {
        if (idCuota != null) {
            List<Map<String, Object>> filas = jdbc.queryForList(VISTA_CUOTA + " WHERE x.id_cuota = ?", idCuota);
            if (filas.isEmpty()) throw ApiException.noEncontrado("La cuota solicitada no existe.");
            Map<String, Object> c = filas.get(0);
            int idUnidad = ((Number) c.get("id_unidad")).intValue();
            String unidad = (String) c.get("unidad");
            String prop = c.get("propietario") != null ? (String) c.get("propietario") : "Propietario";
            BigDecimal saldo = (BigDecimal) c.get("saldo");
            String periodo = String.valueOf(c.get("periodo"));
            String fechaVenc = String.valueOf(c.get("fecha_vencimiento"));
            int dias = c.get("dias_atraso") == null ? 0 : ((Number) c.get("dias_atraso")).intValue();
            String tipoDeuda = dias > 30 ? "deuda en morosidad (" + dias + " dias de atraso)"
                    : dias > 0 ? "deuda vencida (" + dias + " dias de atraso)"
                    : "cuota pendiente";
            String titulo = dias > 30
                    ? "Alerta de morosidad — " + periodo
                    : "Aviso de deuda vencida — " + periodo;
            String mensaje = "La administracion le recuerda que mantiene una " + tipoDeuda
                    + " correspondiente al periodo " + periodo + " por S/ " + saldo
                    + " (vencio el " + fechaVenc + "). Por favor regularice su pago a la brevedad.";
            registrarNotificacion(idUnidad, idCuota, "ALERTA_MOROSIDAD", titulo, mensaje, idAdmin);
            return Map.of("ok", true,
                    "mensaje", "Alerta de deuda enviada a " + prop + " (" + unidad + ") por " + tipoDeuda + " de S/ " + saldo + ". El propietario recibira la notificacion en su cuenta.");
        }
        List<Map<String, Object>> vencidas = morosidad();
        if (vencidas.isEmpty()) {
            return Map.of("ok", true, "total_alertados", 0,
                    "mensaje", "No hay departamentos con cuotas vencidas para alertar.");
        }
        Map<Integer, List<Map<String, Object>>> porUnidad = new LinkedHashMap<>();
        for (Map<String, Object> v : vencidas) {
            porUnidad.computeIfAbsent(((Number) v.get("id_unidad")).intValue(), k -> new ArrayList<>()).add(v);
        }
        for (var entry : porUnidad.entrySet()) {
            List<Map<String, Object>> lista = entry.getValue();
            BigDecimal suma = lista.stream().map(x -> (BigDecimal) x.get("saldo")).reduce(BigDecimal.ZERO, BigDecimal::add);
            int maxDias = lista.stream().mapToInt(x -> x.get("dias_atraso") == null ? 0 : ((Number) x.get("dias_atraso")).intValue()).max().orElse(0);
            String periodosTxt = lista.stream().map(x -> String.valueOf(x.get("periodo"))).distinct().reduce((a, b) -> a + ", " + b).orElse("");
            int idCuotaRef = ((Number) lista.get(0).get("id_cuota")).intValue();
            String titulo = maxDias > 30
                    ? "Alerta formal de morosidad (" + lista.size() + " cuotas vencidas)"
                    : "Aviso de deuda vencida (" + lista.size() + " cuotas)";
            String mensaje = "La administracion le recuerda que registra " + lista.size()
                    + " cuota(s) vencida(s) (" + periodosTxt + ") por un monto total de S/ " + suma
                    + " (hasta " + maxDias + " dias de atraso). Por favor regularice su deuda a la brevedad.";
            registrarNotificacion(entry.getKey(), idCuotaRef, "ALERTA_MOROSIDAD", titulo, mensaje, idAdmin);
        }
        return Map.of("ok", true, "total_alertados", porUnidad.size(),
                "mensaje", "Alerta de morosidad enviada a " + porUnidad.size() + " departamento(s) (" + vencidas.size() + " cuota(s) vencida(s)). Los propietarios veran la notificacion al ingresar.");
    }

    // ===================== Notificaciones del propietario =====================
    private void registrarNotificacion(int idUnidad, Integer idCuota, String tipo, String titulo, String mensaje, Integer enviadoPor) {
        jdbc.update("""
                INSERT INTO notificacion (id_unidad, id_cuota, tipo, titulo, mensaje, leida, fecha_envio, enviado_por)
                VALUES (?, ?, ?, ?, ?, 0, NOW(), ?)""",
                idUnidad, idCuota, tipo, titulo, mensaje, enviadoPor);
    }

    public Map<String, Object> listarNotificaciones(Sesion s) {
        if (!s.tieneAccesoGestion()) {
            if (s.idUnidad() == null) {
                return Map.of("no_leidas", 0, "notificaciones", List.of());
            }
            List<Map<String, Object>> lista = jdbc.queryForList("""
                    SELECT n.id_notificacion, n.id_unidad, n.id_cuota, n.tipo, n.titulo, n.mensaje,
                           n.leida, DATE_FORMAT(n.fecha_envio, '%Y-%m-%d %H:%i') AS fecha_envio,
                           c.periodo, c.estado_cuota
                    FROM notificacion n
                    LEFT JOIN cuota c ON c.id_cuota = n.id_cuota
                    WHERE n.id_unidad = ?
                    ORDER BY n.leida ASC, n.fecha_envio DESC, n.id_notificacion DESC
                    LIMIT 50""", s.idUnidad());
            long noLeidas = lista.stream()
                    .filter(n -> !esLeida(n.get("leida")))
                    .count();
            return Map.of("no_leidas", noLeidas, "notificaciones", lista);
        }
        List<Map<String, Object>> lista = jdbc.queryForList("""
                SELECT n.id_notificacion, n.id_unidad, n.id_cuota, n.tipo, n.titulo, n.mensaje,
                       n.leida, DATE_FORMAT(n.fecha_envio, '%Y-%m-%d %H:%i') AS fecha_envio,
                       CONCAT(un.bloque, ' - Dpto. ', un.numero_unidad) AS unidad,
                       c.periodo
                FROM notificacion n
                JOIN unidad un ON un.id_unidad = n.id_unidad
                LEFT JOIN cuota c ON c.id_cuota = n.id_cuota
                ORDER BY n.fecha_envio DESC, n.id_notificacion DESC
                LIMIT 50""");
        return Map.of("no_leidas", 0, "notificaciones", lista);
    }

    private static boolean esLeida(Object val) {
        if (val == null) return false;
        if (val instanceof Boolean b) return b;
        if (val instanceof Number n) return n.intValue() != 0;
        return "true".equalsIgnoreCase(val.toString()) || "1".equals(val.toString());
    }

    @Transactional
    public Map<String, Object> marcarNotificacionLeida(Sesion s, int idNotificacion) {
        int n;
        if (!s.tieneAccesoGestion()) {
            if (s.idUnidad() == null) throw ApiException.noEncontrado("Notificacion no encontrada.");
            n = jdbc.update("UPDATE notificacion SET leida = 1 WHERE id_notificacion = ? AND id_unidad = ?",
                    idNotificacion, s.idUnidad());
        } else {
            n = jdbc.update("UPDATE notificacion SET leida = 1 WHERE id_notificacion = ?", idNotificacion);
        }
        if (n == 0) throw ApiException.noEncontrado("Notificacion no encontrada.");
        return Map.of("mensaje", "Notificacion marcada como leida.");
    }

    @Transactional
    public Map<String, Object> marcarTodasLeidas(Sesion s) {
        if (s.idUnidad() == null) return Map.of("actualizadas", 0, "mensaje", "Sin notificaciones pendientes.");
        int n = jdbc.update("UPDATE notificacion SET leida = 1 WHERE id_unidad = ? AND leida = 0", s.idUnidad());
        return Map.of("actualizadas", n, "mensaje", "Todas las notificaciones fueron marcadas como leidas.");
    }

    // ===================== RF-041 Dashboard administrativo =====================
    public Map<String, Object> dashboard(String periodo) {
        List<String> todosPeriodos = periodos();
        if (periodo == null || periodo.isBlank()) {
            periodo = todosPeriodos.isEmpty() ? "" : todosPeriodos.get(0);
        }

        // Resumen del periodo seleccionado
        Map<String, Object> r = new LinkedHashMap<>(jdbc.queryForMap("""
                SELECT COUNT(*) AS cuotas,
                       COALESCE(SUM(monto_total), 0) AS total_emitido,
                       COALESCE(SUM(monto_pagado), 0) AS total_recaudado,
                       COALESCE(SUM(GREATEST(saldo, 0)), 0) AS total_pendiente,
                       COALESCE(SUM(CASE WHEN estado_cuota = 'PAGADA' THEN 1 ELSE 0 END), 0) AS pagadas,
                       COALESCE(SUM(CASE WHEN estado_cuota = 'PENDIENTE' THEN 1 ELSE 0 END), 0) AS pendientes,
                       COALESCE(SUM(CASE WHEN estado_cuota = 'VENCIDA' THEN 1 ELSE 0 END), 0) AS vencidas_periodo,
                       COALESCE(SUM(CASE WHEN monto_en_revision > 0 AND saldo > 0 THEN 1 ELSE 0 END), 0) AS en_revision_periodo,
                       COALESCE(SUM(CASE WHEN saldo > 0 THEN 1 ELSE 0 END), 0) AS sin_pagar_periodo
                FROM (""" + VISTA_CUOTA + ") v WHERE v.periodo = ?", periodo));
        r.put("periodo", periodo);

        // Resumen coherente mes por mes (emitido - recaudado = saldo pendiente)
        List<Map<String, Object>> resumenMeses = jdbc.queryForList("""
                SELECT v.periodo,
                       COUNT(*) AS cuotas_emitidas,
                       COALESCE(SUM(CASE WHEN v.estado_cuota = 'PAGADA' THEN 1 ELSE 0 END), 0) AS cuotas_pagadas,
                       COALESCE(SUM(CASE WHEN v.saldo > 0 THEN 1 ELSE 0 END), 0) AS cuotas_sin_pagar,
                       COALESCE(SUM(CASE WHEN v.estado_cuota = 'VENCIDA' THEN 1 ELSE 0 END), 0) AS cuotas_vencidas,
                       COALESCE(SUM(v.monto_total), 0) AS total_emitido,
                       COALESCE(SUM(v.monto_pagado), 0) AS total_recaudado,
                       COALESCE(SUM(GREATEST(v.saldo, 0)), 0) AS saldo_pendiente
                FROM (""" + VISTA_CUOTA + ") v GROUP BY v.periodo ORDER BY v.periodo DESC");

        BigDecimal emitidoAcum = BigDecimal.ZERO;
        BigDecimal recaudadoAcum = BigDecimal.ZERO;
        BigDecimal pendienteAcum = BigDecimal.ZERO;
        int cuotasEmitidasAcum = 0;
        int cuotasPagadasAcum = 0;
        for (Map<String, Object> m : resumenMeses) {
            emitidoAcum = emitidoAcum.add((BigDecimal) m.get("total_emitido"));
            recaudadoAcum = recaudadoAcum.add((BigDecimal) m.get("total_recaudado"));
            pendienteAcum = pendienteAcum.add((BigDecimal) m.get("saldo_pendiente"));
            cuotasEmitidasAcum += ((Number) m.get("cuotas_emitidas")).intValue();
            cuotasPagadasAcum += ((Number) m.get("cuotas_pagadas")).intValue();
        }
        r.put("resumen_meses", resumenMeses);
        r.put("total_emitido_acumulado", emitidoAcum);
        r.put("total_recaudado_acumulado", recaudadoAcum);
        r.put("saldo_pendiente_acumulado", pendienteAcum);
        r.put("cuotas_emitidas_acumulado", cuotasEmitidasAcum);
        r.put("cuotas_pagadas_acumulado", cuotasPagadasAcum);

        // Resumen por usuario/departamento con cuotas sin pagar (morosos > 30d, deudores <= 30d, pendientes)
        List<Map<String, Object>> usuariosDeuda = jdbc.queryForList("""
                SELECT v.id_unidad,
                       MAX(v.unidad) AS unidad,
                       MAX(v.propietario) AS propietario,
                       COUNT(*) AS cuotas_pendientes,
                       COALESCE(SUM(CASE WHEN v.estado_cuota = 'VENCIDA' THEN 1 ELSE 0 END), 0) AS cuotas_vencidas,
                       MAX(CASE WHEN v.estado_cuota = 'VENCIDA' THEN v.dias_atraso ELSE 0 END) AS max_dias_atraso,
                       COALESCE(SUM(GREATEST(v.saldo, 0)), 0) AS saldo_pendiente,
                       COALESCE(SUM(CASE WHEN v.estado_cuota = 'VENCIDA' THEN GREATEST(v.saldo, 0) ELSE 0 END), 0) AS saldo_vencido,
                       CASE
                           WHEN MAX(CASE WHEN v.estado_cuota = 'VENCIDA' THEN v.dias_atraso ELSE 0 END) > 30 THEN 'MOROSO'
                           WHEN MAX(CASE WHEN v.estado_cuota = 'VENCIDA' THEN v.dias_atraso ELSE 0 END) > 0 THEN 'DEUDOR'
                           ELSE 'PENDIENTE'
                       END AS estado_deuda
                FROM (""" + VISTA_CUOTA + ") v WHERE v.saldo > 0 GROUP BY v.id_unidad ORDER BY max_dias_atraso DESC, saldo_pendiente DESC, unidad ASC");

        int totalMorosos = 0;
        int totalDeudores = 0;
        int cuotasVencidasTotal = 0;
        BigDecimal deudaVencidaTotal = BigDecimal.ZERO;
        for (Map<String, Object> u : usuariosDeuda) {
            String est = String.valueOf(u.get("estado_deuda"));
            if ("MOROSO".equals(est)) totalMorosos++;
            else if ("DEUDOR".equals(est)) totalDeudores++;
            cuotasVencidasTotal += ((Number) u.get("cuotas_vencidas")).intValue();
            deudaVencidaTotal = deudaVencidaTotal.add((BigDecimal) u.get("saldo_vencido"));
        }

        r.put("resumen_usuarios_deuda", usuariosDeuda);
        r.put("unidades_morosas", totalMorosos + totalDeudores);
        r.put("total_morosos", totalMorosos);
        r.put("total_deudores", totalDeudores);
        r.put("cuotas_vencidas", cuotasVencidasTotal);
        r.put("deuda_vencida", deudaVencidaTotal);

        r.put("pagos_en_revision", jdbc.queryForObject("SELECT COUNT(*) FROM pago WHERE estado_pago = 'EN_REVISION'", Integer.class));
        Integer alertasSeguridad = 0;
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM solicitud_recuperacion WHERE estado = 'PENDIENTE'", Integer.class);
            if (n != null) alertasSeguridad = n;
        } catch (Exception ignored) { /* tabla aun no migrada */ }
        r.put("alertas_seguridad", alertasSeguridad);
        r.put("unidades", unidadesActivas());
        return r;
    }

    private int unidadesActivas() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM unidad WHERE estado = 'ACTIVA'", Integer.class);
        return n == null ? 0 : n;
    }

    private int exoneradosVigilanciaActivos() {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM unidad WHERE estado = 'ACTIVA' AND numero_unidad IN (?,?,?,?,?)",
                Integer.class, EXONERADOS_VIGILANCIA.toArray());
        return n == null ? 0 : n;
    }
}
