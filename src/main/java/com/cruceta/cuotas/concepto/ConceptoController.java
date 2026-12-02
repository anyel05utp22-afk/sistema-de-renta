package com.cruceta.cuotas.concepto;

import com.cruceta.cuotas.auth.AuthService;
import com.cruceta.cuotas.comun.ApiException;
import com.cruceta.cuotas.comun.Datos;
import com.cruceta.cuotas.cuota.CuotaService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** RF-009 Configurar conceptos de cobro (gastos del edificio). */
@RestController
@RequestMapping("/api/conceptos")
public class ConceptoController {

    private final JdbcTemplate jdbc;
    private final AuthService auth;
    private final CuotaService cuotas;

    public ConceptoController(JdbcTemplate jdbc, AuthService auth, CuotaService cuotas) {
        this.jdbc = jdbc;
        this.auth = auth;
        this.cuotas = cuotas;
    }

    @GetMapping
    public List<Map<String, Object>> listar(@RequestHeader(value = "Authorization", required = false) String a,
            @RequestParam(required = false) String tipo) {
        auth.requerir(a);
        if (tipo != null && !tipo.isBlank()) {
            return jdbc.queryForList(
                    "SELECT id_concepto, nombre_concepto, tipo_concepto, monto_base FROM concepto_cobro WHERE tipo_concepto = ? ORDER BY id_concepto",
                    tipo.trim());
        }
        return jdbc.queryForList(
                "SELECT id_concepto, nombre_concepto, tipo_concepto, monto_base FROM concepto_cobro ORDER BY id_concepto");
    }

    @PostMapping
    public Map<String, Object> crear(@RequestHeader(value = "Authorization", required = false) String a,
            @RequestBody Map<String, Object> b) {
        auth.requerirAdmin(a);
        String nombre = Datos.obligatorio(b, "nombre_concepto", "Nombre del concepto");
        String tipo = Datos.obligatorio(b, "tipo_concepto", "Tipo");
        BigDecimal monto = validarMonto(b);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM concepto_cobro WHERE LOWER(nombre_concepto) = LOWER(?)",
                Integer.class, nombre);
        if (n != null && n > 0)
            throw ApiException.validacion("El concepto \"" + nombre + "\" ya existe.");
        jdbc.update("INSERT INTO concepto_cobro (nombre_concepto, tipo_concepto, monto_base) VALUES (?,?,?)", nombre,
                tipo, monto);
        return Map.of("mensaje", "Concepto registrado correctamente.");
    }

    @PutMapping("/{id}")
    @Transactional
    public Map<String, Object> editar(@RequestHeader(value = "Authorization", required = false) String a,
            @PathVariable int id, @RequestBody Map<String, Object> b) {
        auth.requerirAdmin(a);
        String nombre = Datos.obligatorio(b, "nombre_concepto", "Nombre del concepto");
        String tipo = Datos.obligatorio(b, "tipo_concepto", "Tipo");
        BigDecimal monto = validarMonto(b);
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM concepto_cobro WHERE LOWER(nombre_concepto) = LOWER(?) AND id_concepto <> ?",
                Integer.class, nombre, id);
        if (n != null && n > 0)
            throw ApiException.validacion("Ya existe otro concepto con ese nombre.");
        int updated = jdbc.update(
                "UPDATE concepto_cobro SET nombre_concepto = ?, tipo_concepto = ?, monto_base = ? WHERE id_concepto = ?",
                nombre, tipo, monto, id);
        if (updated == 0)
            throw ApiException.noEncontrado("El concepto solicitado no existe.");

        String periodo = Datos.texto(b, "periodo");
        Map<String, Object> resp = new LinkedHashMap<>();
        if (!periodo.isEmpty()) {
            Map<String, Object> aj = cuotas.ajustarConceptoEnPeriodo(id, nombre, monto, periodo);
            int actualizadas = ((Number) aj.get("actualizadas")).intValue();
            int omitidas = ((Number) aj.get("omitidas_pagadas")).intValue();
            BigDecimal porUnidad = (BigDecimal) aj.get("monto_por_unidad");
            String msg;
            if (actualizadas > 0) {
                msg = "Concepto actualizado. Se ajustaron " + actualizadas + " cuota(s) pendientes del periodo "
                        + periodo + " (S/ " + porUnidad + " por departamento)"
                        + (omitidas > 0 ? "; se conservaron " + omitidas + " cuota(s) ya pagadas." : ".");
            } else if (omitidas > 0) {
                msg = "Concepto actualizado en el catalogo. Todas las cuotas del periodo " + periodo
                        + " ya tienen pagos registrados y se conservaron sin cambios.";
            } else {
                msg = "Concepto actualizado en el catalogo (no existen cuotas emitidas para el periodo " + periodo + ").";
            }
            resp.put("mensaje", msg);
            resp.put("periodo", periodo);
            resp.put("cuotas_actualizadas", actualizadas);
            resp.put("cuotas_omitidas", omitidas);
            resp.put("monto_por_unidad", porUnidad);
        } else {
            resp.put("mensaje", "Concepto actualizado correctamente.");
        }
        return resp;
    }

    private BigDecimal validarMonto(Map<String, Object> b) {
        BigDecimal m = Datos.monto(b.get("monto_base"), "Monto base");
        if (m.signum() < 0)
            throw ApiException.validacion("El monto base no puede ser negativo.");
        return m;
    }
}
