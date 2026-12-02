package com.cruceta.cuotas;

import com.cruceta.cuotas.auth.AuthService;
import com.cruceta.cuotas.auth.RecuperacionService;
import com.cruceta.cuotas.auth.Sesion;
import com.cruceta.cuotas.comun.ApiException;
import com.cruceta.cuotas.comun.CabecerasSeguridadFilter;
import com.cruceta.cuotas.comun.Datos;
import com.cruceta.cuotas.comun.GlobalExceptionHandler;
import com.cruceta.cuotas.comun.LimitadorPeticiones;
import com.cruceta.cuotas.concepto.ConceptoController;
import com.cruceta.cuotas.cuota.CuotaService;
import com.cruceta.cuotas.pago.PagoController;
import com.cruceta.cuotas.pago.PagoService;
import com.cruceta.cuotas.unidad.UnidadController;
import com.cruceta.cuotas.usuario.UsuarioController;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SecurityFixesTest {

    @Test
    void h1_bcryptGeneraHashesUnicosConSalYVerificaCorrectamente() {
        String h1 = AuthService.hash("ClaveSegura#2026");
        String h2 = AuthService.hash("ClaveSegura#2026");

        assertTrue(h1.startsWith("$2a$10$"), "Debe usar BCrypt ($2a$10$)");
        assertTrue(h2.startsWith("$2a$10$"), "Debe usar BCrypt ($2a$10$)");
        assertNotEquals(h1, h2, "Cada hash debe tener una sal aleatoria distinta");
        assertTrue(AuthService.verificarContrasena("ClaveSegura#2026", h1));
        assertTrue(AuthService.verificarContrasena("ClaveSegura#2026", h2));
        assertFalse(AuthService.verificarContrasena("ClaveIncorrecta", h1));
    }

    @Test
    void h1_migracionTransparenteDesdeSha256ABcryptEnLogin() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        String legacySha256 = HexFormat.of().formatHex(md.digest("claveLegacy99".getBytes(StandardCharsets.UTF_8)));

        Map<String, Object> fila = new HashMap<>();
        fila.put("id_usuario", 99);
        fila.put("nombre", "Ana");
        fila.put("apellido", "Perez");
        fila.put("correo", "ana@cruceta.com");
        fila.put("contrasena", legacySha256);
        fila.put("estado_cuenta", "ACTIVO");
        fila.put("intentos_fallidos", 0);
        fila.put("bloqueado_hasta", null);
        fila.put("debe_cambiar_contrasena", 0);
        fila.put("nombre_rol", "PROPIETARIO");
        fila.put("id_unidad", 1);
        fila.put("unidad", "Piso 1 - Dpto. 101");

        when(jdbc.queryForList(anyString(), eq("ana@cruceta.com"))).thenReturn(List.of(fila));

        AuthService auth = new AuthService(jdbc, 5, 15, 30);
        Map<String, Object> res = auth.iniciarSesion("ana@cruceta.com", "claveLegacy99");
        assertNotNull(res.get("token"));

        // Debe haber actualizado la contrasena a un hash BCrypt
        verify(jdbc).update(eq("UPDATE usuario SET contrasena = ? WHERE id_usuario = ?"),
                argThat((Object h) -> h instanceof String s && s.startsWith("$2a$")), eq(99));
    }

    @Test
    void h2_bloqueoTrasCincoIntentosFallidosConMismoMensajeGenerico() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String bcrypt = AuthService.hash("Correcta!2026");

        Map<String, Object> fila = new HashMap<>();
        fila.put("id_usuario", 1);
        fila.put("nombre", "Rosa");
        fila.put("apellido", "Quispe");
        fila.put("correo", "admin@cruceta.com");
        fila.put("contrasena", bcrypt);
        fila.put("estado_cuenta", "ACTIVO");
        fila.put("intentos_fallidos", 0);
        fila.put("bloqueado_hasta", null);
        fila.put("debe_cambiar_contrasena", 0);
        fila.put("nombre_rol", "ADMINISTRADOR");
        fila.put("id_unidad", null);
        fila.put("unidad", null);

        when(jdbc.queryForList(anyString(), eq("admin@cruceta.com"))).thenReturn(List.of(fila));
        when(jdbc.queryForList(anyString(), eq("noexiste@cruceta.com"))).thenReturn(List.of());

        AuthService auth = new AuthService(jdbc, 5, 15, 30);

        String msgInexistente = assertThrows(ApiException.class,
                () -> auth.iniciarSesion("noexiste@cruceta.com", "mal")).getMessage();

        for (int i = 0; i < 5; i++) {
            final int intento = i;
            ApiException ex = assertThrows(ApiException.class,
                    () -> auth.iniciarSesion("admin@cruceta.com", "incorrecta" + intento, "10.0.0.1"));
            assertEquals(msgInexistente, ex.getMessage(), "El mensaje debe ser siempre generico");
        }

        // Al 6to intento desde la misma IP, incluso con la contrasena correcta, debe seguir bloqueado
        ApiException bloqueado = assertThrows(ApiException.class,
                () -> auth.iniciarSesion("admin@cruceta.com", "Correcta!2026", "10.0.0.1"));
        assertEquals(HttpStatus.UNAUTHORIZED, bloqueado.getStatus());
        assertEquals(msgInexistente, bloqueado.getMessage());

        // Desde otra IP legitima, el admin no queda bloqueado por un atacante externo
        Map<String, Object> okOtraIp = auth.iniciarSesion("admin@cruceta.com", "Correcta!2026", "10.0.0.2");
        assertNotNull(okOtraIp.get("token"));
    }

    @Test
    void p3_limitadorPeticionesBloqueaAlSuperarMaximoYPoliticaContrasenas() {
        LimitadorPeticiones lim = new LimitadorPeticiones();
        lim.exigir("ip1", 2, Duration.ofMinutes(15));
        lim.exigir("ip1", 2, Duration.ofMinutes(15));
        ApiException ex = assertThrows(ApiException.class, () -> lim.exigir("ip1", 2, Duration.ofMinutes(15)));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatus());

        assertThrows(ApiException.class, () -> AuthService.validarPolitica("12345678"));
        assertThrows(ApiException.class, () -> AuthService.validarPolitica("password"));
        assertThrows(ApiException.class, () -> AuthService.validarPolitica("sololetras"));
        assertThrows(ApiException.class, () -> AuthService.validarPolitica("98765432"));
        assertDoesNotThrow(() -> AuthService.validarPolitica("Segura2026"));
    }

    @Test
    void h3_sesionExpiraPorInactividad() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String bcrypt = AuthService.hash("Correcta!2026");
        Map<String, Object> fila = new HashMap<>();
        fila.put("id_usuario", 1);
        fila.put("nombre", "Rosa");
        fila.put("apellido", "Quispe");
        fila.put("correo", "admin@cruceta.com");
        fila.put("contrasena", bcrypt);
        fila.put("estado_cuenta", "ACTIVO");
        fila.put("intentos_fallidos", 0);
        fila.put("bloqueado_hasta", null);
        fila.put("debe_cambiar_contrasena", 0);
        fila.put("nombre_rol", "ADMINISTRADOR");
        fila.put("id_unidad", null);
        fila.put("unidad", null);

        when(jdbc.queryForList(anyString(), eq("admin@cruceta.com"))).thenReturn(List.of(fila));

        // Usar constructor package-private via reflexion con timeout de 150ms
        var ctor = AuthService.class.getDeclaredConstructor(JdbcTemplate.class, int.class, Duration.class, Duration.class);
        ctor.setAccessible(true);
        AuthService auth = ctor.newInstance(jdbc, 5, Duration.ofMinutes(15), Duration.ofMillis(150));

        String token = (String) auth.iniciarSesion("admin@cruceta.com", "Correcta!2026").get("token");
        assertNotNull(auth.requerir("Bearer " + token));

        Thread.sleep(220);

        ApiException expirada = assertThrows(ApiException.class, () -> auth.requerir("Bearer " + token));
        assertEquals(HttpStatus.UNAUTHORIZED, expirada.getStatus());
    }

    @Test
    void h3_comprobanteAutenticaPorCabeceraAuthorizationYNoPorQueryParam() throws Exception {
        Method m = PagoController.class.getMethod("archivo", String.class, int.class);
        Parameter[] params = m.getParameters();
        assertNotNull(params[0].getAnnotation(RequestHeader.class), "El token debe viajar en cabecera Authorization");
        assertEquals("Authorization", params[0].getAnnotation(RequestHeader.class).value());
        for (Parameter p : params) {
            assertNull(p.getAnnotation(RequestParam.class), "No debe aceptar token como parametro en la URL");
        }
    }

    @Test
    void h4_contrasenaTemporalAleatoriaYCambioObligatorio() {
        String t1 = AuthService.generarContrasenaTemporal();
        String t2 = AuthService.generarContrasenaTemporal();
        assertTrue(t1.length() >= 12);
        assertNotEquals(t1, t2);
        assertTrue(t1.chars().anyMatch(Character::isUpperCase));
        assertTrue(t1.chars().anyMatch(Character::isLowerCase));
        assertTrue(t1.chars().anyMatch(Character::isDigit));

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String bcryptTemp = AuthService.hash(t1);
        Map<String, Object> fila = new HashMap<>();
        fila.put("id_usuario", 5);
        fila.put("nombre", "Luis");
        fila.put("apellido", "Torres");
        fila.put("correo", "luis@email.com");
        fila.put("contrasena", bcryptTemp);
        fila.put("estado_cuenta", "ACTIVO");
        fila.put("intentos_fallidos", 0);
        fila.put("bloqueado_hasta", null);
        fila.put("debe_cambiar_contrasena", 1);
        fila.put("nombre_rol", "PROPIETARIO");
        fila.put("id_unidad", 1);
        fila.put("unidad", "Piso 1 - Dpto. 101");

        when(jdbc.queryForList(anyString(), eq("luis@email.com"))).thenReturn(List.of(fila));
        when(jdbc.queryForObject(eq("SELECT contrasena FROM usuario WHERE id_usuario = ?"), eq(String.class), eq(5)))
                .thenReturn(bcryptTemp);

        AuthService auth = new AuthService(jdbc, 5, 15, 30);
        Map<String, Object> loginRes = auth.iniciarSesion("luis@email.com", t1);
        String token = (String) loginRes.get("token");
        Sesion s = (Sesion) loginRes.get("usuario");
        assertTrue(s.debeCambiarContrasena());

        // No puede acceder a endpoints normales hasta cambiar contrasena
        ApiException bloqueado = assertThrows(ApiException.class, () -> auth.requerir("Bearer " + token));
        assertEquals(HttpStatus.FORBIDDEN, bloqueado.getStatus());

        // Contrasena menor a 8 caracteres rechazada
        assertThrows(ApiException.class, () -> auth.cambiarContrasenaObligatoria("Bearer " + token, t1, "corta77"));

        // Cambio valido desbloquea la sesion
        Map<String, Object> cambio = auth.cambiarContrasenaObligatoria("Bearer " + token, t1, "NuevaClave!2026");
        assertFalse(((Sesion) cambio.get("usuario")).debeCambiarContrasena());
        assertDoesNotThrow(() -> auth.requerir("Bearer " + token));
    }

    @Test
    void h4_registroRechazaContrasenaCortaOIgualAlDniYGeneraTemporalSiVacia() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuthService auth = mock(AuthService.class);
        when(auth.requerirAdmin(any())).thenReturn(new Sesion(1, "Admin", "admin@cruceta.com", "ADMINISTRADOR", null, null, false));
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any())).thenReturn(0);

        UsuarioController ctrl = new UsuarioController(jdbc, auth);

        Map<String, Object> bodyCorta = new HashMap<>(Map.of(
                "nombre", "Juan", "apellido", "Lopez", "dni", "42000111",
                "correo", "juan@email.com", "id_rol", 2, "id_unidad", 1, "contrasena", "123456"));
        assertThrows(ApiException.class, () -> ctrl.registrar("Bearer x", bodyCorta));

        Map<String, Object> bodyDni = new HashMap<>(Map.of(
                "nombre", "Juan", "apellido", "Lopez", "dni", "42000111",
                "correo", "juan@email.com", "id_rol", 2, "id_unidad", 1, "contrasena", "42000111"));
        assertThrows(ApiException.class, () -> ctrl.registrar("Bearer x", bodyDni));

        Map<String, Object> bodyVacia = new HashMap<>(Map.of(
                "nombre", "Juan", "apellido", "Lopez", "dni", "42000111",
                "correo", "juan@email.com", "id_rol", 2, "id_unidad", 1, "contrasena", ""));
        Map<String, Object> ok = ctrl.registrar("Bearer x", bodyVacia);
        assertNotNull(ok.get("contrasena_temporal"));
        assertNotEquals("42000111", ok.get("contrasena_temporal"));
        assertTrue(ok.get("contrasena_temporal").toString().length() >= 12);
    }

    @Test
    void ps06_validacionMagicBytesRechazaArchivosDisfrazados() throws Exception {
        Method m = PagoService.class.getDeclaredMethod("contenidoValidoParaExtension",
                org.springframework.web.multipart.MultipartFile.class, String.class);
        m.setAccessible(true);

        MockMultipartFile pdfReal = new MockMultipartFile("archivo", "v.pdf", "application/pdf",
                "%PDF-1.4\ncontenido".getBytes(StandardCharsets.US_ASCII));
        MockMultipartFile pdfFalso = new MockMultipartFile("archivo", "v.pdf", "application/pdf",
                "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile jpgReal = new MockMultipartFile("archivo", "v.jpg", "image/jpeg",
                new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0});
        MockMultipartFile pngReal = new MockMultipartFile("archivo", "v.png", "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        MockMultipartFile pngFalso = new MockMultipartFile("archivo", "v.png", "image/png",
                "texto plano falso".getBytes(StandardCharsets.UTF_8));

        assertTrue((Boolean) m.invoke(null, pdfReal, "pdf"));
        assertFalse((Boolean) m.invoke(null, pdfFalso, "pdf"));
        assertTrue((Boolean) m.invoke(null, jpgReal, "jpg"));
        assertTrue((Boolean) m.invoke(null, pngReal, "png"));
        assertFalse((Boolean) m.invoke(null, pngFalso, "png"));
    }

    @Test
    void obsMenor3_unidadesSoloExponePropiaUnidadAPropietarios() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuthService auth = mock(AuthService.class);
        when(auth.requerir("Bearer prop"))
                .thenReturn(new Sesion(2, "Luis Torres", "luis@email.com", "PROPIETARIO", 1, "Piso 1 - Dpto. 101", false));
        List<Map<String, Object>> propia = new ArrayList<>();
        propia.add(Map.of("id_unidad", 1, "bloque", "Piso 1", "numero_unidad", "101", "estado", "ACTIVA"));
        when(jdbc.queryForList(contains("WHERE un.id_unidad = ?"), eq(1))).thenReturn(propia);

        UnidadController ctrl = new UnidadController(jdbc, auth);
        List<Map<String, Object>> res = ctrl.listar("Bearer prop");
        assertEquals(1, res.size());
        assertFalse(res.get(0).containsKey("propietario"));
        verify(jdbc).queryForList(contains("WHERE un.id_unidad = ?"), eq(1));
    }

    @Test
    void rf005_recuperacionConBoletaDesactivaCuentaYActualizaContrasenaTrasAprobacion() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuthService auth = mock(AuthService.class);
        RecuperacionService rec = new RecuperacionService(jdbc, auth);

        // 1. Archivo invalido (magic bytes falsos) es rechazado
        MockMultipartFile falso = new MockMultipartFile("archivo", "boleta.png", "image/png",
                "esto no es una imagen png".getBytes(StandardCharsets.UTF_8));
        assertThrows(ApiException.class, () -> rec.solicitar("luis.torres@email.com", falso));

        // 2. Solicitud valida con PNG real desactiva la cuenta e invalida sesiones
        MockMultipartFile pngReal = new MockMultipartFile("archivo", "boleta.png", "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00});
        Map<String, Object> usr = Map.of("id_usuario", 2, "correo", "luis.torres@email.com",
                "estado_cuenta", "ACTIVO", "nombre_rol", "PROPIETARIO");
        when(jdbc.queryForList(contains("FROM usuario u"), eq("luis.torres@email.com"))).thenReturn(List.of(usr));
        when(jdbc.queryForObject(contains("FROM solicitud_recuperacion"), eq(Integer.class), eq(2))).thenReturn(0);

        Map<String, Object> sol = rec.solicitar("luis.torres@email.com", pngReal);
        assertEquals("PENDIENTE", sol.get("estado"));
        verify(jdbc).update("UPDATE usuario SET estado_cuenta = 'INACTIVO' WHERE id_usuario = ?", 2);
        verify(auth).invalidarSesionesDeUsuario(2);

        // 3. Aprobacion por administrador
        when(jdbc.queryForList(contains("WHERE id_solicitud = ?"), eq(10)))
                .thenReturn(List.of(Map.of("id_solicitud", 10, "id_usuario", 2, "correo", "luis.torres@email.com", "estado", "PENDIENTE")));
        Map<String, Object> aprob = rec.aprobar(10, 1);
        assertTrue(aprob.get("mensaje").toString().contains("aprobada"));

        // 4. Confirmacion de nueva contrasena: exige DNI correcto, coincidencia, politica fuerte y clave distinta a la anterior
        when(jdbc.queryForList(contains("estado = 'APROBADA'"), eq("luis.torres@email.com")))
                .thenReturn(List.of(Map.of("id_solicitud", 10, "id_usuario", 2)));
        when(jdbc.queryForObject("SELECT dni FROM usuario WHERE id_usuario = ?", String.class, 2))
                .thenReturn("41000101");
        when(jdbc.queryForObject("SELECT contrasena FROM usuario WHERE id_usuario = ?", String.class, 2))
                .thenReturn(AuthService.hash("ClaveAnterior#2025"));

        assertThrows(ApiException.class, () -> rec.confirmarNuevaContrasena("luis.torres@email.com", "41000101", "ClaveNueva!1", "OtraClave!2"));
        assertThrows(ApiException.class, () -> rec.confirmarNuevaContrasena("luis.torres@email.com", "41000101", "corta1", "corta1"));
        assertThrows(ApiException.class, () -> rec.confirmarNuevaContrasena("luis.torres@email.com", "41000101", "12345678", "12345678"));
        assertThrows(ApiException.class, () -> rec.confirmarNuevaContrasena("luis.torres@email.com", "99999999", "NuevaSegura#2026", "NuevaSegura#2026"));
        ApiException misma = assertThrows(ApiException.class,
                () -> rec.confirmarNuevaContrasena("luis.torres@email.com", "41000101", "ClaveAnterior#2025", "ClaveAnterior#2025"));
        assertTrue(misma.getMessage().toLowerCase().contains("diferente"));

        Map<String, Object> fin = rec.confirmarNuevaContrasena("luis.torres@email.com", "41000101", "NuevaSegura#2026", "NuevaSegura#2026");
        assertTrue(fin.get("mensaje").toString().contains("actualizada"));
        verify(jdbc).update(contains("SET contrasena = ?, estado_cuenta = 'ACTIVO'"),
                argThat((Object h) -> h instanceof String s && s.startsWith("$2a$")), eq(2));
        verify(jdbc).update(contains("SET estado = 'COMPLETADA'"), eq(10));
    }

    @Test
    void p5_p6_calculoRechazaDuplicadosYAjustaCuotaDeUnSoloConceptoYRegistraGastoMensual() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM unidad WHERE estado = 'ACTIVA'", Integer.class)).thenReturn(20);
        when(jdbc.queryForObject(contains("numero_unidad IN"), eq(Integer.class), any(Object[].class))).thenReturn(5);
        when(jdbc.queryForObject("SELECT nombre_concepto FROM concepto_cobro WHERE id_concepto = ?", String.class, 1))
                .thenReturn("Pago recibo de agua");

        CuotaService svc = new CuotaService(jdbc);

        // Concepto repetido debe fallar
        List<Map<String, Object>> duplicados = List.of(
                Map.of("id_concepto", 1, "monto", "100"),
                Map.of("id_concepto", 1, "monto", "200")
        );
        assertThrows(ApiException.class, () -> svc.calcular(duplicados));

        // Generacion con UN solo concepto (1660.10 / 20 = 83.01 -> redondeo techo = 84.00 -> ajuste +0.99 en idx 0)
        when(jdbc.queryForList("SELECT id_unidad, numero_unidad FROM unidad WHERE estado = 'ACTIVA'"))
                .thenReturn(List.of(Map.of("id_unidad", 1, "numero_unidad", "101")));
        when(jdbc.queryForObject("SELECT COUNT(*) FROM cuota WHERE id_unidad = ? AND periodo = ?", Integer.class, 1, "2026-12"))
                .thenReturn(0);
        when(jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class)).thenReturn(500);

        Map<String, Object> res = svc.generar("2026-12", "2026-12-30",
                List.of(Map.of("id_concepto", 1, "monto", "1660.10")));
        assertEquals(1, res.get("generadas"));
        // El detalle insertado debe llevar el monto redondeado completo (84.00)
        verify(jdbc).update("INSERT INTO detalle_cuota (id_cuota, id_concepto, monto_concepto) VALUES (?,?,?)",
                500, 1, new BigDecimal("84.00"));
        // Y el gasto real del edificio se guarda en gasto_mensual
        verify(jdbc).update(contains("INSERT INTO gasto_mensual"), eq("2026-12"), eq(1), eq(new BigDecimal("1660.10")));
    }

    @Test
    void p9_cabecerasSeguridadYStrictTransportSoloEnHttps() throws Exception {
        CabecerasSeguridadFilter filtro = new CabecerasSeguridadFilter();

        MockHttpServletRequest reqHttp = new MockHttpServletRequest("GET", "/");
        reqHttp.setSecure(false);
        MockHttpServletResponse resHttp = new MockHttpServletResponse();
        filtro.doFilter(reqHttp, resHttp, new MockFilterChain());

        assertEquals("DENY", resHttp.getHeader("X-Frame-Options"));
        assertEquals("nosniff", resHttp.getHeader("X-Content-Type-Options"));
        assertEquals("no-referrer", resHttp.getHeader("Referrer-Policy"));
        String csp = resHttp.getHeader("Content-Security-Policy");
        assertNotNull(csp);
        assertTrue(csp.contains("frame-ancestors 'none'"));
        assertTrue(csp.contains("frame-src 'self' blob:"));
        assertNull(resHttp.getHeader("Strict-Transport-Security"));

        MockHttpServletRequest reqHttps = new MockHttpServletRequest("GET", "/");
        reqHttps.setSecure(true);
        MockHttpServletResponse resHttps = new MockHttpServletResponse();
        filtro.doFilter(reqHttps, resHttps, new MockFilterChain());
        assertEquals("max-age=31536000", resHttps.getHeader("Strict-Transport-Security"));
    }

    @Test
    void p10_p2_validacionesEstadoRolMontoY404() {
        // Monto fuera de rango
        assertThrows(ApiException.class, () -> Datos.monto("999999999.99", "Gasto"));
        assertThrows(ApiException.class, () -> Datos.monto("-100000000.00", "Gasto"));
        assertEquals(new BigDecimal("150.50"), Datos.monto("150.5", "Gasto"));

        // 404 para EmptyResultDataAccessException
        GlobalExceptionHandler geh = new GlobalExceptionHandler();
        var r404 = geh.noExiste(new EmptyResultDataAccessException(1));
        assertEquals(HttpStatus.NOT_FOUND, r404.getStatusCode());

        // Validacion de estado y rol + invalidacion de sesiones al cambiar rol
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuthService auth = mock(AuthService.class);
        when(auth.requerirAdmin(any())).thenReturn(new Sesion(1, "Admin", "admin@cruceta.com", "ADMINISTRADOR", null, null, false));

        UsuarioController ctrl = new UsuarioController(jdbc, auth);
        assertThrows(ApiException.class, () -> ctrl.cambiarEstado("Bearer a", 2, Map.of("estado_cuenta", "BORRADO")));

        when(jdbc.queryForObject("SELECT COUNT(*) FROM rol WHERE id_rol = ?", Integer.class, 99)).thenReturn(0);
        assertThrows(ApiException.class, () -> ctrl.asignarRol("Bearer a", 2, Map.of("id_rol", 99)));

        when(jdbc.queryForObject("SELECT COUNT(*) FROM rol WHERE id_rol = ?", Integer.class, 1)).thenReturn(1);
        when(jdbc.update("UPDATE usuario SET id_rol = ? WHERE id_usuario = ?", 1, 2)).thenReturn(1);
        ctrl.asignarRol("Bearer a", 2, Map.of("id_rol", 1));
        verify(auth).invalidarSesionesDeUsuario(2);
    }

    @Test
    void p11_registrarPagoBloqueaCuotaConForUpdateAntesDeLeerSaldo() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CuotaService cuotas = mock(CuotaService.class);
        PagoService pagos = new PagoService(jdbc, cuotas, "./uploads");
        Sesion admin = new Sesion(1, "Admin", "admin@cruceta.com", "ADMINISTRADOR", null, null, false);

        Map<String, Object> cuota = new HashMap<>();
        cuota.put("id_cuota", 42);
        cuota.put("id_unidad", 3);
        cuota.put("estado_cuota", "PENDIENTE");
        cuota.put("saldo", new BigDecimal("115.00"));
        cuota.put("monto_en_revision", BigDecimal.ZERO);

        when(jdbc.queryForList("SELECT id_cuota FROM cuota WHERE id_cuota = ? FOR UPDATE", 42))
                .thenReturn(List.of(Map.of("id_cuota", 42)));
        when(cuotas.obtener(admin, 42)).thenReturn(cuota);
        when(jdbc.queryForList(contains("FROM usuario WHERE id_unidad"), eq(Integer.class), eq(3)))
                .thenReturn(List.of(4));
        when(jdbc.queryForObject("SELECT LAST_INSERT_ID()", Integer.class)).thenReturn(77);
        when(jdbc.queryForObject("SELECT numero_recibo FROM recibo WHERE id_pago = ?", String.class, 77))
                .thenReturn("004077");

        Map<String, Object> res = pagos.registrar(admin, 42, "115.00", "EFECTIVO", "", "2026-11-20", null);
        assertEquals("VALIDADO", res.get("estado_pago"));

        InOrder orden = inOrder(jdbc, cuotas);
        orden.verify(jdbc).queryForList("SELECT id_cuota FROM cuota WHERE id_cuota = ? FOR UPDATE", 42);
        orden.verify(cuotas).obtener(admin, 42);
    }

    @Test
    void rf005_rechazarSolicitudRecuperacionReactivaCuentaYLimpiaIntentos() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuthService auth = mock(AuthService.class);
        RecuperacionService rec = new RecuperacionService(jdbc, auth);

        when(jdbc.queryForList(contains("WHERE id_solicitud = ?"), eq(25)))
                .thenReturn(List.of(Map.of(
                        "id_solicitud", 25,
                        "id_usuario", 18,
                        "correo", "kevin@delgado.com",
                        "estado", "PENDIENTE")));

        // Sin motivo debe rechazar con validacion
        assertThrows(ApiException.class, () -> rec.rechazar(25, 1, "   "));

        // Con motivo valido marca RECHAZADA, reactiva cuenta y limpia intentos de login
        Map<String, Object> r = rec.rechazar(25, 1, "Comprobante no corresponde");
        assertTrue(r.get("mensaje").toString().contains("reactivada"));
        verify(jdbc).update(contains("SET estado = 'RECHAZADA'"), eq("Comprobante no corresponde"), eq(1), eq(25));
        verify(jdbc).update(contains("SET estado_cuenta = 'ACTIVO'"), eq(18));
        verify(auth).limpiarIntentosCorreo("kevin@delgado.com");
    }

    @Test
    void rf009_editarConceptoConPeriodoRecalculaCuotasPendientesYConservaPagadas() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuthService auth = mock(AuthService.class);
        when(auth.requerirAdmin(any())).thenReturn(new Sesion(1, "Admin", "admin@cruceta.com", "ADMINISTRADOR", null, null, false));

        CuotaService cuotas = new CuotaService(jdbc);
        ConceptoController ctrl = new ConceptoController(jdbc, auth, cuotas);

        when(jdbc.queryForObject(contains("FROM concepto_cobro"), eq(Integer.class), eq("Ruptura de tubo (agua)"), eq(8))).thenReturn(0);
        when(jdbc.update(contains("UPDATE concepto_cobro SET"), eq("Ruptura de tubo (agua)"), eq("COBRO"), eq(new BigDecimal("1000.00")), eq(8)))
                .thenReturn(1);
        when(jdbc.queryForList(contains("FROM cuota c"), eq("2026-11"))).thenReturn(List.of(
                Map.of("id_cuota", 101, "estado_cuota", "VENCIDA", "numero_unidad", "303", "monto_pagado", BigDecimal.ZERO),
                Map.of("id_cuota", 102, "estado_cuota", "PAGADA", "numero_unidad", "101", "monto_pagado", new BigDecimal("105.00"))
        ));
        when(jdbc.queryForObject("SELECT COUNT(*) FROM unidad WHERE estado = 'ACTIVA'", Integer.class)).thenReturn(20);
        when(jdbc.queryForObject(contains("numero_unidad IN"), eq(Integer.class), any(Object[].class))).thenReturn(5);
        when(jdbc.queryForMap(contains("WHERE x.id_cuota = ?"), eq(101))).thenReturn(Map.of(
                "saldo", new BigDecimal("165.00"),
                "fecha_vencimiento", "2026-11-25",
                "monto_en_revision", BigDecimal.ZERO
        ));

        Map<String, Object> res = ctrl.editar("Bearer adm", 8, Map.of(
                "nombre_concepto", "Ruptura de tubo (agua)",
                "tipo_concepto", "COBRO",
                "monto_base", "1000.00",
                "periodo", "2026-11"
        ));

        assertEquals(1, res.get("cuotas_actualizadas"));
        assertEquals(1, res.get("cuotas_omitidas"));
        assertEquals(new BigDecimal("50.00"), res.get("monto_por_unidad"));
        verify(jdbc).update(contains("INSERT INTO gasto_mensual"), eq("2026-11"), eq(8), eq(new BigDecimal("1000.00")));
        verify(jdbc).update(contains("INSERT INTO detalle_cuota"), eq(101), eq(8), eq(new BigDecimal("50.00")));
        verify(jdbc, never()).update(contains("INSERT INTO detalle_cuota"), eq(102), anyInt(), any());
    }

    @Test
    void rf024_alertaMorosidadGuardaNotificacionYPropietarioLaConsultaYMarcaLeida() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CuotaService svc = new CuotaService(jdbc);

        Map<String, Object> cuotaMora = new HashMap<>();
        cuotaMora.put("id_cuota", 55);
        cuotaMora.put("id_unidad", 11);
        cuotaMora.put("unidad", "Piso 3 - Dpto. 303");
        cuotaMora.put("propietario", "Patricia Nunez Ortiz");
        cuotaMora.put("saldo", new BigDecimal("115.00"));
        cuotaMora.put("periodo", "2026-09");
        cuotaMora.put("fecha_vencimiento", "2026-09-30");
        cuotaMora.put("dias_atraso", 63);

        when(jdbc.queryForList(contains("WHERE x.id_cuota = ?"), eq(55))).thenReturn(List.of(cuotaMora));

        Map<String, Object> res = svc.alertarMorosidad(55, 1);
        assertEquals(true, res.get("ok"));
        verify(jdbc).update(contains("INSERT INTO notificacion"),
                eq(11), eq(55), eq("ALERTA_MOROSIDAD"),
                contains("2026-09"), contains("115.00"), eq(1));

        Sesion prop = new Sesion(12, "Patricia Nunez", "patricia.nunez@email.com", "PROPIETARIO", 11, "Piso 3 - Dpto. 303", false);
        when(jdbc.queryForList(contains("FROM notificacion n"), eq(11))).thenReturn(List.of(
                Map.of("id_notificacion", 1, "id_unidad", 11, "id_cuota", 55, "tipo", "ALERTA_MOROSIDAD",
                        "titulo", "Alerta de morosidad — 2026-09", "mensaje", "Debe S/ 115.00", "leida", Boolean.FALSE, "fecha_envio", "2026-12-02 10:50"),
                Map.of("id_notificacion", 2, "id_unidad", 11, "id_cuota", 56, "tipo", "RECORDATORIO",
                        "titulo", "Recordatorio — 2026-08", "mensaje", "Pagado", "leida", Boolean.TRUE, "fecha_envio", "2026-11-01 10:00")
        ));
        Map<String, Object> band = svc.listarNotificaciones(prop);
        assertEquals(1L, band.get("no_leidas"));

        when(jdbc.update("UPDATE notificacion SET leida = 1 WHERE id_notificacion = ? AND id_unidad = ?", 1, 11)).thenReturn(1);
        Map<String, Object> leida = svc.marcarNotificacionLeida(prop, 1);
        assertTrue(leida.get("mensaje").toString().contains("leida"));
    }
}
