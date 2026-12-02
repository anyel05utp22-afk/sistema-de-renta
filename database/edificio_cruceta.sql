-- =====================================================================
--  SCRIPT SQL COMPLETO PARA MYSQL WORKBENCH / CONSOLA
--  Sistema Web "Residencial La Cruceta - Block 73"
-- =====================================================================

DROP DATABASE IF EXISTS edificio_cruceta;
CREATE DATABASE edificio_cruceta CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE edificio_cruceta;
-- =====================================================================
--  EDIFICIO LA CRUCETA - Sistema de cobro de cuotas de mantenimiento
--  Esquema basado en el diagrama de clases / BD del proyecto.
--  (Se ejecuta automaticamente al iniciar la aplicacion)
-- =====================================================================

CREATE TABLE IF NOT EXISTS rol (
    id_rol      INT AUTO_INCREMENT PRIMARY KEY,
    nombre_rol  VARCHAR(40) NOT NULL UNIQUE
);

CREATE TABLE IF NOT EXISTS unidad (
    id_unidad      INT AUTO_INCREMENT PRIMARY KEY,
    bloque         VARCHAR(20) NOT NULL,
    numero_unidad  VARCHAR(20) NOT NULL,
    estado         VARCHAR(20) NOT NULL DEFAULT 'ACTIVA',
    CONSTRAINT uq_unidad UNIQUE (bloque, numero_unidad)
);

-- Cada departamento (unidad) tiene su propio duenio (usuario con rol PROPIETARIO).
-- La columna "contrasena" almacena el hash BCrypt con sal aleatoria unica (RF-003).
CREATE TABLE IF NOT EXISTS usuario (
    id_usuario               INT AUTO_INCREMENT PRIMARY KEY,
    dni                      VARCHAR(15)  NOT NULL UNIQUE,
    nombre                   VARCHAR(80)  NOT NULL,
    apellido                 VARCHAR(80)  NOT NULL,
    fecha_nacimiento         DATE NULL,
    telefono                 VARCHAR(20)  NULL,
    correo                   VARCHAR(120) NOT NULL UNIQUE,
    direccion                VARCHAR(150) NULL,
    contrasena               VARCHAR(100) NOT NULL,
    id_rol                   INT NOT NULL,
    id_unidad                INT NULL,
    estado_cuenta            VARCHAR(20)  NOT NULL DEFAULT 'ACTIVO',
    intentos_fallidos        INT NOT NULL DEFAULT 0,
    bloqueado_hasta          DATETIME NULL,
    debe_cambiar_contrasena  TINYINT(1) NOT NULL DEFAULT 0,
    CONSTRAINT fk_usuario_rol    FOREIGN KEY (id_rol)    REFERENCES rol(id_rol),
    CONSTRAINT fk_usuario_unidad FOREIGN KEY (id_unidad) REFERENCES unidad(id_unidad)
);

ALTER TABLE usuario MODIFY COLUMN contrasena VARCHAR(100) NOT NULL;

-- Conceptos de gasto del edificio (vigilancia, limpieza, agua, luz...)
-- monto_base = gasto mensual referencial; cada mes el administrador
-- ingresa lo realmente gastado y eso se reparte entre los departamentos.
CREATE TABLE IF NOT EXISTS concepto_cobro (
    id_concepto      INT AUTO_INCREMENT PRIMARY KEY,
    nombre_concepto  VARCHAR(100) NOT NULL UNIQUE,
    tipo_concepto    VARCHAR(30)  NOT NULL,
    monto_base       DECIMAL(10,2) NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS cuota (
    id_cuota           INT AUTO_INCREMENT PRIMARY KEY,
    id_unidad          INT NOT NULL,
    periodo            VARCHAR(7) NOT NULL,          -- formato AAAA-MM
    fecha_emision      DATE NOT NULL,
    fecha_vencimiento  DATE NOT NULL,
    estado_cuota       VARCHAR(20) NOT NULL DEFAULT 'PENDIENTE',
    CONSTRAINT uq_cuota_periodo UNIQUE (id_unidad, periodo),
    CONSTRAINT fk_cuota_unidad FOREIGN KEY (id_unidad) REFERENCES unidad(id_unidad)
);

CREATE TABLE IF NOT EXISTS detalle_cuota (
    id_cuota        INT NOT NULL,
    id_concepto     INT NOT NULL,
    monto_concepto  DECIMAL(10,2) NOT NULL,
    PRIMARY KEY (id_cuota, id_concepto),
    CONSTRAINT fk_detalle_cuota    FOREIGN KEY (id_cuota)    REFERENCES cuota(id_cuota) ON DELETE CASCADE,
    CONSTRAINT fk_detalle_concepto FOREIGN KEY (id_concepto) REFERENCES concepto_cobro(id_concepto)
);

CREATE TABLE IF NOT EXISTS pago (
    id_pago        INT AUTO_INCREMENT PRIMARY KEY,
    id_cuota       INT NOT NULL,
    id_usuario     INT NOT NULL,
    fecha_pago     DATE NOT NULL,
    monto_pagado   DECIMAL(10,2) NOT NULL,
    metodo_pago    VARCHAR(30) NULL,                  -- opcional (Escenario 3)
    nro_operacion  VARCHAR(50) NULL,
    estado_pago    VARCHAR(20) NOT NULL DEFAULT 'EN_REVISION',
    CONSTRAINT fk_pago_cuota   FOREIGN KEY (id_cuota)   REFERENCES cuota(id_cuota),
    CONSTRAINT fk_pago_usuario FOREIGN KEY (id_usuario) REFERENCES usuario(id_usuario)
);

-- Se agrega "observacion" para guardar el motivo de rechazo (RF-020).
CREATE TABLE IF NOT EXISTS comprobante (
    id_comprobante     INT AUTO_INCREMENT PRIMARY KEY,
    id_pago            INT NOT NULL,
    archivo            VARCHAR(255) NOT NULL,
    fecha_carga        DATETIME NOT NULL,
    estado_validacion  VARCHAR(20) NOT NULL DEFAULT 'PENDIENTE',
    observacion        VARCHAR(200) NULL,
    CONSTRAINT fk_comprobante_pago FOREIGN KEY (id_pago) REFERENCES pago(id_pago)
);

CREATE TABLE IF NOT EXISTS recibo (
    id_recibo      INT AUTO_INCREMENT PRIMARY KEY,
    numero_recibo  VARCHAR(30) NOT NULL UNIQUE,
    fecha_emision  DATE NOT NULL,
    id_pago        INT NOT NULL UNIQUE,
    observacion    VARCHAR(200) NULL,
    CONSTRAINT fk_recibo_pago FOREIGN KEY (id_pago) REFERENCES pago(id_pago)
);

CREATE TABLE IF NOT EXISTS solicitud_recuperacion (
    id_solicitud      INT AUTO_INCREMENT PRIMARY KEY,
    id_usuario        INT NOT NULL,
    correo            VARCHAR(120) NOT NULL,
    archivo_nombre    VARCHAR(255) NOT NULL,
    archivo_tipo      VARCHAR(80)  NOT NULL,
    archivo_datos     MEDIUMBLOB   NOT NULL,
    estado            VARCHAR(20)  NOT NULL DEFAULT 'PENDIENTE',
    observacion       VARCHAR(255) NULL,
    fecha_solicitud   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    fecha_resolucion  DATETIME     NULL,
    resuelto_por      INT          NULL,
    CONSTRAINT fk_sol_rec_usuario FOREIGN KEY (id_usuario) REFERENCES usuario(id_usuario)
);

CREATE TABLE IF NOT EXISTS gasto_mensual (
    periodo      VARCHAR(7)    NOT NULL,
    id_concepto  INT           NOT NULL,
    monto        DECIMAL(10,2) NOT NULL,
    PRIMARY KEY (periodo, id_concepto),
    CONSTRAINT fk_gasto_concepto FOREIGN KEY (id_concepto) REFERENCES concepto_cobro(id_concepto)
);

CREATE TABLE IF NOT EXISTS notificacion (
    id_notificacion  INT AUTO_INCREMENT PRIMARY KEY,
    id_unidad        INT          NOT NULL,
    id_cuota         INT          NULL,
    tipo             VARCHAR(30)  NOT NULL DEFAULT 'ALERTA_MOROSIDAD',
    titulo           VARCHAR(150) NOT NULL,
    mensaje          VARCHAR(500) NOT NULL,
    leida            TINYINT(1)   NOT NULL DEFAULT 0,
    fecha_envio      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    enviado_por      INT          NULL,
    CONSTRAINT fk_notif_unidad FOREIGN KEY (id_unidad) REFERENCES unidad(id_unidad),
    CONSTRAINT fk_notif_cuota  FOREIGN KEY (id_cuota)  REFERENCES cuota(id_cuota) ON DELETE SET NULL
);


-- =====================================================================
--  DATOS REALES: RESIDENCIAL LA CRUCETA - BLOCK 73 (SURCO)
--  - 20 departamentos (5 pisos x 4 departamentos: 101..104 a 501..504)
--  - 20 propietarios (1 por departamento) + 1 Administrador de La Directiva
--  - Contrasenas almacenadas exclusivamente como hashes BCrypt unicos ($2a$10$...)
--  - Conceptos de pago reales segun hoja de compromisos (sin ascensor):
--      * Gastos generales divididos entre los 20 departamentos
--      * Servicio de vigilancia y seguridad: fijo S/. 10.00 solo para 15 dptos
--        (NO pagan vigilancia: 101, 301, 401, 402 y 502)
--  - Metodos de pago: solo YAPE o EFECTIVO
--  - Numeracion de recibos: correlativo tipo 004148
-- =====================================================================

INSERT IGNORE INTO rol (id_rol, nombre_rol) VALUES
 (1, 'ADMINISTRADOR'),
 (2, 'PROPIETARIO');

UPDATE usuario SET id_rol = 2 WHERE id_rol = 3;
DELETE FROM rol WHERE id_rol = 3 OR UPPER(nombre_rol) = 'RESIDENTE';

-- 20 departamentos distribuidos por pisos (5 pisos x 4 departamentos por piso)
INSERT IGNORE INTO unidad (id_unidad, bloque, numero_unidad, estado) VALUES
 (1,  'Piso 1', '101', 'ACTIVA'),
 (2,  'Piso 1', '102', 'ACTIVA'),
 (3,  'Piso 1', '103', 'ACTIVA'),
 (4,  'Piso 1', '104', 'ACTIVA'),
 (5,  'Piso 2', '201', 'ACTIVA'),
 (6,  'Piso 2', '202', 'ACTIVA'),
 (7,  'Piso 2', '203', 'ACTIVA'),
 (8,  'Piso 2', '204', 'ACTIVA'),
 (9,  'Piso 3', '301', 'ACTIVA'),
 (10, 'Piso 3', '302', 'ACTIVA'),
 (11, 'Piso 3', '303', 'ACTIVA'),
 (12, 'Piso 3', '304', 'ACTIVA'),
 (13, 'Piso 4', '401', 'ACTIVA'),
 (14, 'Piso 4', '402', 'ACTIVA'),
 (15, 'Piso 4', '403', 'ACTIVA'),
 (16, 'Piso 4', '404', 'ACTIVA'),
 (17, 'Piso 5', '501', 'ACTIVA'),
 (18, 'Piso 5', '502', 'ACTIVA'),
 (19, 'Piso 5', '503', 'ACTIVA'),
 (20, 'Piso 5', '504', 'ACTIVA');

-- Actualizar unidades existentes si tenian 'Block 73' a distribucion por pisos
UPDATE unidad SET bloque = CONCAT('Piso ', LEFT(numero_unidad, 1)) WHERE bloque LIKE '%Block%';

-- 1 Administrador (La Directiva) + 20 Propietarios (hashes BCrypt con sal aleatoria unica)
INSERT IGNORE INTO usuario (id_usuario, dni, nombre, apellido, fecha_nacimiento, telefono, correo, direccion, contrasena, id_rol, id_unidad, estado_cuenta) VALUES
 (1,  '40000001', 'Rosa',           'Quispe Huaman',    '1980-03-12', '987000001', 'admin@cruceta.com',           'Residencial La Cruceta - Directiva', '$2a$10$qWI6ydf4gH.VS.X5kryilO72RP2x6Qd1wnjORl.dsKnSUw/StIyYW', 1, NULL, 'ACTIVO'),
 (2,  '41000101', 'Luis',           'Torres Vega',      '1975-06-02', '987100101', 'luis.torres@email.com',       'Piso 1 - Dpto. 101',                 '$2a$10$3aEACwu27pJKNiuPEZ9v5.rCfs8xx1u/6vT56WX7q5fvL9uHymBAi', 2, 1,  'ACTIVO'),
 (3,  '41000102', 'Maria',          'Flores Rojas',     '1982-11-21', '987100102', 'maria.flores@email.com',      'Piso 1 - Dpto. 102',                 '$2a$10$NEFTMG7WxTpuMvGTwwsBeu5HnMIKc1hiiFbE7r0Qs0ub6ZAqdXUpu', 2, 2,  'ACTIVO'),
 (4,  '41000103', 'Jorge',          'Ramirez Paz',      '1979-01-15', '987100103', 'jorge.ramirez@email.com',     'Piso 1 - Dpto. 103',                 '$2a$10$Puj4M6liAJWPpU5JlhHHr.2DmomS97x.jJgvME0E.4I7ivBnoft.u', 2, 3,  'ACTIVO'),
 (5,  '41000104', 'Ana',            'Castillo Soto',    '1990-08-30', '987100104', 'ana.castillo@email.com',      'Piso 1 - Dpto. 104',                 '$2a$10$qwjbvHt065ANfLwIeBtj8egIpsX3A/mfn6DGi2w.K/F5Jl4MsaYua', 2, 4,  'ACTIVO'),
 (6,  '41000201', 'Pedro',          'Salazar Leon',     '1968-04-09', '987100201', 'pedro.salazar@email.com',     'Piso 2 - Dpto. 201',                 '$2a$10$VEypyjEBXzbeWMhk7AcSSu9Y1UcVLhF08bYjpuAUdb8LP59cx3V2e', 2, 5,  'ACTIVO'),
 (7,  '41000202', 'Lucia',          'Herrera Diaz',     '1985-12-01', '987100202', 'lucia.herrera@email.com',     'Piso 2 - Dpto. 202',                 '$2a$10$L7St5ZpygJERPOtI1JEeAOwVwhxG.ozKdYizRq8855ntNGMjDpG..', 2, 6,  'ACTIVO'),
 (8,  '41000203', 'Miguel',         'Chavez Rios',      '1977-02-18', '987100203', 'miguel.chavez@email.com',     'Piso 2 - Dpto. 203',                 '$2a$10$JFH2ak.BzGWPTyLtk0NK3OPj0nKp.lI0n.KqiEuQicPDumd6dn4Hq', 2, 7,  'ACTIVO'),
 (9,  '41000204', 'Carmen',         'Vargas Medina',    '1988-07-07', '987100204', 'carmen.vargas@email.com',     'Piso 2 - Dpto. 204',                 '$2a$10$geoOP2nPVJu3azIKpX.vNOtkzH9kbnmnDzT1sZA4mk93BG5WMoGd6', 2, 8,  'ACTIVO'),
 (10, '41000301', 'Ricardo',        'Mejia Campos',     '1972-09-25', '987100301', 'ricardo.mejia@email.com',     'Piso 3 - Dpto. 301',                 '$2a$10$G04Za3v9s60IaDD1D4p0AuWw8oEflAaYW6UcePFtysel.JEo0ymAa', 2, 9,  'ACTIVO'),
 (11, '41000302', 'Carlos Alberto', 'Mendoza Ruiz',     '1984-02-27', '991234567', 'carlos.mendoza@email.com',    'Piso 3 - Dpto. 302',                 '$2a$10$0ILUX9QP914hhDQ0jjddWeLt91zsuY6P6nH3zOTmjPpOSXitU/NJa', 2, 10, 'ACTIVO'),
 (12, '41000303', 'Patricia',       'Nunez Ortiz',      '1993-05-14', '987100303', 'patricia.nunez@email.com',    'Piso 3 - Dpto. 303',                 '$2a$10$SSSsJ0EwHBEHqjL.YyU1yuHjN6RQmbOCpbkvyWUlVeOyH3xVQAmzq', 2, 11, 'ACTIVO'),
 (13, '41000304', 'Fernando',       'Rojas Aguilar',    '1981-10-03', '987100304', 'fernando.rojas@email.com',    'Piso 3 - Dpto. 304',                 '$2a$10$EVvsasY3B8H2Ng80yybbJedF44J9JFOfCA7i9BEuhLsglJ/noya/m', 2, 12, 'ACTIVO'),
 (14, '41000401', 'Elena',          'Morales Pineda',   '1976-04-19', '987100401', 'elena.morales@email.com',     'Piso 4 - Dpto. 401',                 '$2a$10$xyWiMZAD23YkIoN85VzHYO/xp16fZgE31MI7WIgNW07VMjXbPIaci', 2, 13, 'ACTIVO'),
 (15, '41000402', 'Roberto',        'Silva Paredes',    '1983-09-11', '987100402', 'roberto.silva@email.com',     'Piso 4 - Dpto. 402',                 '$2a$10$61yqF.bteBtpc.H8fRYfsu3XzSoTvQxGJtTYPTu08QVYWT1JvfsFG', 2, 14, 'ACTIVO'),
 (16, '41000403', 'Gabriela',       'Castro Luna',      '1991-01-28', '987100403', 'gabriela.castro@email.com',   'Piso 4 - Dpto. 403',                 '$2a$10$wh.cULyRyTRfb/UaX835GuklgFJWRyAU1MQweKKY.FX0ofMUQyUea', 2, 15, 'ACTIVO'),
 (17, '41000404', 'Hugo',           'Benites Espinoza', '1970-12-08', '987100404', 'hugo.benites@email.com',      'Piso 4 - Dpto. 404',                 '$2a$10$qCzFs8cgiQL7xVq8IdvQoefeBbe/gve6G0/wzGuPfdzlrOM5ByOUu', 2, 16, 'ACTIVO'),
 (18, '41000501', 'Maria',          'Lozano',           '1978-05-25', '987100501', 'maria.lozano@email.com',      'Piso 5 - Dpto. 501',                 '$2a$10$4tnhs0rmybZwoWNoTvTgQu4uArfnSzjOUzMRaHqrWm9PEPW.VWbYC', 2, 17, 'ACTIVO'),
 (19, '41000502', 'Raul',           'Paredes Gomez',    '1986-08-14', '987100502', 'raul.paredes@email.com',      'Piso 5 - Dpto. 502',                 '$2a$10$ttQK7QcMf/ubjwxSVcVDKeVe23BECQ5i9PcLj6NIb0ZDXvK/gDyG.', 2, 18, 'ACTIVO'),
 (20, '41000503', 'Silvia',         'Aguilar Ramos',    '1989-11-04', '987100503', 'silvia.aguilar@email.com',    'Piso 5 - Dpto. 503',                 '$2a$10$PJT0mUtEEhrn9a4tLuqLIOpBih1rv40i1RCjZcqk94ivZ9lmUiBNK', 2, 19, 'ACTIVO'),
 (21, '41000504', 'Oscar',          'Delgado Vera',     '1974-03-22', '987100504', 'oscar.delgado@email.com',     'Piso 5 - Dpto. 504',                 '$2a$10$6pu9DfhTHDV05qNtfFKnVuOYqiu.qCij0w.8Pi0HE/f9G4xp7mNwa', 2, 20, 'ACTIVO');

-- Migracion idempotente: si una BD existente aun conserva los hashes SHA-256 heredados, se reemplazan por BCrypt
UPDATE usuario SET contrasena = '$2a$10$qWI6ydf4gH.VS.X5kryilO72RP2x6Qd1wnjORl.dsKnSUw/StIyYW' WHERE id_usuario = 1  AND contrasena IN ('240be518fabd2724ddb6f04eeb1da5967448d7e831c08c8fa822809f74c720a9', '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92');
UPDATE usuario SET contrasena = '$2a$10$3aEACwu27pJKNiuPEZ9v5.rCfs8xx1u/6vT56WX7q5fvL9uHymBAi' WHERE id_usuario = 2  AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$NEFTMG7WxTpuMvGTwwsBeu5HnMIKc1hiiFbE7r0Qs0ub6ZAqdXUpu' WHERE id_usuario = 3  AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$Puj4M6liAJWPpU5JlhHHr.2DmomS97x.jJgvME0E.4I7ivBnoft.u' WHERE id_usuario = 4  AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$qwjbvHt065ANfLwIeBtj8egIpsX3A/mfn6DGi2w.K/F5Jl4MsaYua' WHERE id_usuario = 5  AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$VEypyjEBXzbeWMhk7AcSSu9Y1UcVLhF08bYjpuAUdb8LP59cx3V2e' WHERE id_usuario = 6  AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$L7St5ZpygJERPOtI1JEeAOwVwhxG.ozKdYizRq8855ntNGMjDpG..' WHERE id_usuario = 7  AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$JFH2ak.BzGWPTyLtk0NK3OPj0nKp.lI0n.KqiEuQicPDumd6dn4Hq' WHERE id_usuario = 8  AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$geoOP2nPVJu3azIKpX.vNOtkzH9kbnmnDzT1sZA4mk93BG5WMoGd6' WHERE id_usuario = 9  AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$G04Za3v9s60IaDD1D4p0AuWw8oEflAaYW6UcePFtysel.JEo0ymAa' WHERE id_usuario = 10 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$0ILUX9QP914hhDQ0jjddWeLt91zsuY6P6nH3zOTmjPpOSXitU/NJa' WHERE id_usuario = 11 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$SSSsJ0EwHBEHqjL.YyU1yuHjN6RQmbOCpbkvyWUlVeOyH3xVQAmzq' WHERE id_usuario = 12 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$EVvsasY3B8H2Ng80yybbJedF44J9JFOfCA7i9BEuhLsglJ/noya/m' WHERE id_usuario = 13 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$xyWiMZAD23YkIoN85VzHYO/xp16fZgE31MI7WIgNW07VMjXbPIaci' WHERE id_usuario = 14 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$61yqF.bteBtpc.H8fRYfsu3XzSoTvQxGJtTYPTu08QVYWT1JvfsFG' WHERE id_usuario = 15 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$wh.cULyRyTRfb/UaX835GuklgFJWRyAU1MQweKKY.FX0ofMUQyUea' WHERE id_usuario = 16 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$qCzFs8cgiQL7xVq8IdvQoefeBbe/gve6G0/wzGuPfdzlrOM5ByOUu' WHERE id_usuario = 17 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$4tnhs0rmybZwoWNoTvTgQu4uArfnSzjOUzMRaHqrWm9PEPW.VWbYC' WHERE id_usuario = 18 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$ttQK7QcMf/ubjwxSVcVDKeVe23BECQ5i9PcLj6NIb0ZDXvK/gDyG.' WHERE id_usuario = 19 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$PJT0mUtEEhrn9a4tLuqLIOpBih1rv40i1RCjZcqk94ivZ9lmUiBNK' WHERE id_usuario = 20 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';
UPDATE usuario SET contrasena = '$2a$10$6pu9DfhTHDV05qNtfFKnVuOYqiu.qCij0w.8Pi0HE/f9G4xp7mNwa' WHERE id_usuario = 21 AND contrasena = '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92';

UPDATE usuario SET direccion = REPLACE(direccion, 'Residencial La Cruceta Block 73 - Directiva', 'Residencial La Cruceta - Directiva') WHERE direccion LIKE '%Block 73%';
UPDATE usuario SET direccion = REPLACE(direccion, 'Block 73 - ', '') WHERE direccion LIKE '%Block 73%';

-- Conceptos reales segun el Resumen de Compromisos de Pago de Octubre 2026 (sin ascensor)
INSERT IGNORE INTO concepto_cobro (id_concepto, nombre_concepto, tipo_concepto, monto_base) VALUES
 (1, 'Pago recibo de agua',              'VARIABLE', 1660.10),
 (2, 'Pago recibo de luz',               'VARIABLE',  117.90),
 (3, 'Pago de limpieza del edificio',    'FIJO',      300.00),
 (4, 'Impresion y fotocopia',            'VARIABLE',    3.00),
 (5, 'Pasajes',                          'VARIABLE',    9.00),
 (6, 'Compra de una cinta maskingtape',  'VARIABLE',    4.00),
 (7, 'Servicio de vigilancia y seguridad','FIJO',     150.00);

-- ---------------------------------------------------------------------
-- Cuotas de Agosto, Septiembre, Octubre y Noviembre 2026 (20 departamentos)
-- Quedan exactamente 2 morosos (> 30 dias, con 3 cuotas vencidas c/u: Dptos 303 y 403)
-- y 4 deudores (<= 30 dias: Dptos 203 y 202 en Oct+Nov; Dptos 104 y 103 en Nov).
-- ---------------------------------------------------------------------
INSERT IGNORE INTO cuota (id_unidad, periodo, fecha_emision, fecha_vencimiento, estado_cuota)
SELECT id_unidad, '2026-08', '2026-08-01', '2026-08-31', 'PAGADA'
FROM unidad;

INSERT IGNORE INTO cuota (id_unidad, periodo, fecha_emision, fecha_vencimiento, estado_cuota)
SELECT id_unidad, '2026-09', '2026-09-01', '2026-09-30',
       CASE WHEN id_unidad IN (11, 15) THEN 'VENCIDA' ELSE 'PAGADA' END
FROM unidad;

INSERT IGNORE INTO cuota (id_unidad, periodo, fecha_emision, fecha_vencimiento, estado_cuota)
SELECT id_unidad, '2026-10', '2026-10-01',
       CASE
           WHEN id_unidad = 6 THEN '2026-11-16'
           WHEN id_unidad = 7 THEN '2026-11-12'
           ELSE '2026-10-31'
       END,
       CASE WHEN id_unidad IN (6, 7, 11, 15) THEN 'VENCIDA' ELSE 'PAGADA' END
FROM unidad;

INSERT IGNORE INTO cuota (id_unidad, periodo, fecha_emision, fecha_vencimiento, estado_cuota)
SELECT id_unidad, '2026-11', '2026-11-01',
       CASE
           WHEN id_unidad = 3 THEN '2026-11-26'
           WHEN id_unidad = 4 THEN '2026-11-22'
           WHEN id_unidad IN (6, 7, 11, 15) THEN '2026-11-25'
           ELSE '2026-11-30'
       END,
       CASE WHEN id_unidad IN (3, 4, 6, 7, 11, 15) THEN 'VENCIDA' ELSE 'PAGADA' END
FROM unidad;

-- Desglose por departamento:
--   - Conceptos 1..6 (S/. 2,094.00) se dividen entre 20 dptos = S/. 104.70 redondeado a S/. 105.00
--   - Concepto 7 (Vigilancia S/. 150.00): S/. 10.00 fijo para 15 dptos; S/. 0.00 para 101, 301, 401, 402 y 502
--   - Total aporte final: S/. 105.00 (exonerados de vigilancia) o S/. 115.00 (con vigilancia)
INSERT IGNORE INTO detalle_cuota (id_cuota, id_concepto, monto_concepto)
SELECT c.id_cuota, d.id_concepto,
       CASE
           WHEN d.id_concepto = 7 AND u.numero_unidad IN ('101','301','401','402','502') THEN 0.00
           WHEN d.id_concepto = 7 THEN 10.00
           ELSE d.monto_unitario
       END
FROM cuota c
JOIN unidad u ON u.id_unidad = c.id_unidad
CROSS JOIN (
          SELECT 1 AS id_concepto, 83.00 AS monto_unitario
    UNION ALL SELECT 2,  5.90
    UNION ALL SELECT 3, 15.00
    UNION ALL SELECT 4,  0.15
    UNION ALL SELECT 5,  0.45
    UNION ALL SELECT 6,  0.50
    UNION ALL SELECT 7, 10.00
) d;

-- ---------------------------------------------------------------------
-- Pagos (solo YAPE o EFECTIVO)
-- ---------------------------------------------------------------------
-- Agosto: pagaron los 20 departamentos
INSERT IGNORE INTO pago (id_pago, id_cuota, id_usuario, fecha_pago, monto_pagado, metodo_pago, nro_operacion, estado_pago)
SELECT 100 + c.id_unidad, c.id_cuota, u.id_usuario, '2026-08-25',
       (SELECT SUM(d.monto_concepto) FROM detalle_cuota d WHERE d.id_cuota = c.id_cuota),
       CASE MOD(c.id_unidad, 2) WHEN 0 THEN 'YAPE' ELSE 'EFECTIVO' END,
       CASE MOD(c.id_unidad, 2) WHEN 0 THEN CONCAT('YAPE-8', LPAD(c.id_unidad, 4, '0')) ELSE CONCAT('0040', LPAD(c.id_unidad, 2, '0')) END,
       'VALIDADO'
FROM cuota c JOIN usuario u ON u.id_unidad = c.id_unidad AND u.id_rol = 2
WHERE c.periodo = '2026-08'
  AND NOT EXISTS (SELECT 1 FROM pago p WHERE p.id_cuota = c.id_cuota AND p.estado_pago = 'VALIDADO');

-- Septiembre: pagaron 18 departamentos; 2 morosos (> 30 dias): Dpto. 303 (11) y Dpto. 403 (15)
INSERT IGNORE INTO pago (id_pago, id_cuota, id_usuario, fecha_pago, monto_pagado, metodo_pago, nro_operacion, estado_pago)
SELECT 200 + c.id_unidad, c.id_cuota, u.id_usuario, '2026-09-25',
       (SELECT SUM(d.monto_concepto) FROM detalle_cuota d WHERE d.id_cuota = c.id_cuota),
       CASE MOD(c.id_unidad, 2) WHEN 0 THEN 'YAPE' ELSE 'EFECTIVO' END,
       CASE MOD(c.id_unidad, 2) WHEN 0 THEN CONCAT('YAPE-9', LPAD(c.id_unidad, 4, '0')) ELSE CONCAT('0041', LPAD(c.id_unidad, 2, '0')) END,
       'VALIDADO'
FROM cuota c JOIN usuario u ON u.id_unidad = c.id_unidad AND u.id_rol = 2
WHERE c.periodo = '2026-09' AND c.id_unidad NOT IN (11, 15)
  AND NOT EXISTS (SELECT 1 FROM pago p WHERE p.id_cuota = c.id_cuota AND p.estado_pago = 'VALIDADO');

-- Octubre: pagaron 16 departamentos; deben 2 morosos (11, 15) y 2 deudores (6, 7)
INSERT IGNORE INTO pago (id_pago, id_cuota, id_usuario, fecha_pago, monto_pagado, metodo_pago, nro_operacion, estado_pago)
SELECT 300 + c.id_unidad, c.id_cuota, u.id_usuario, '2026-10-25',
       (SELECT SUM(d.monto_concepto) FROM detalle_cuota d WHERE d.id_cuota = c.id_cuota),
       CASE WHEN c.id_unidad = 17 THEN 'EFECTIVO' WHEN MOD(c.id_unidad, 2) = 0 THEN 'YAPE' ELSE 'EFECTIVO' END,
       CASE WHEN c.id_unidad = 17 THEN '004148'
            WHEN MOD(c.id_unidad, 2) = 0 THEN CONCAT('YAPE-10', LPAD(c.id_unidad, 3, '0'))
            ELSE CONCAT('0041', LPAD(30 + c.id_unidad, 2, '0')) END,
       'VALIDADO'
FROM cuota c JOIN usuario u ON u.id_unidad = c.id_unidad AND u.id_rol = 2
WHERE c.periodo = '2026-10' AND c.id_unidad NOT IN (6, 7, 11, 15)
  AND NOT EXISTS (SELECT 1 FROM pago p WHERE p.id_cuota = c.id_cuota AND p.estado_pago = 'VALIDADO');

-- Noviembre: pagaron 14 departamentos; deben los 2 morosos (11, 15) y los 4 deudores (3, 4, 6, 7)
INSERT IGNORE INTO pago (id_pago, id_cuota, id_usuario, fecha_pago, monto_pagado, metodo_pago, nro_operacion, estado_pago)
SELECT 400 + c.id_unidad, c.id_cuota, u.id_usuario, '2026-11-25',
       (SELECT SUM(d.monto_concepto) FROM detalle_cuota d WHERE d.id_cuota = c.id_cuota),
       CASE MOD(c.id_unidad, 2) WHEN 0 THEN 'YAPE' ELSE 'EFECTIVO' END,
       CASE MOD(c.id_unidad, 2) WHEN 0 THEN CONCAT('YAPE-11', LPAD(c.id_unidad, 3, '0')) ELSE CONCAT('0042', LPAD(c.id_unidad, 2, '0')) END,
       'VALIDADO'
FROM cuota c JOIN usuario u ON u.id_unidad = c.id_unidad AND u.id_rol = 2
WHERE c.periodo = '2026-11' AND c.id_unidad NOT IN (3, 4, 6, 7, 11, 15)
  AND NOT EXISTS (SELECT 1 FROM pago p WHERE p.id_cuota = c.id_cuota AND p.estado_pago = 'VALIDADO');

-- Comprobantes (apuntan a la boleta individual de pago de cada propietario)
INSERT IGNORE INTO comprobante (id_comprobante, id_pago, archivo, fecha_carga, estado_validacion, observacion)
SELECT p.id_pago, p.id_pago, CONCAT('seed/voucher_', p.id_pago, '.svg'), TIMESTAMP(p.fecha_pago, '10:30:00'),
       CASE p.estado_pago WHEN 'VALIDADO' THEN 'VALIDADO' WHEN 'RECHAZADO' THEN 'RECHAZADO' ELSE 'PENDIENTE' END,
       NULL
FROM pago p;

UPDATE comprobante SET archivo = CONCAT('seed/voucher_', id_pago, '.svg') WHERE archivo = 'seed/voucher_demo.svg';

-- Recibos emitidos con numeracion correlativa de 6 digitos (ej. 004148 para Maria Lozano - Dpto. 501)
INSERT IGNORE INTO recibo (id_recibo, numero_recibo, fecha_emision, id_pago, observacion)
SELECT p.id_pago,
       CASE WHEN p.id_pago = 317 THEN '004148' ELSE LPAD(4000 + p.id_pago, 6, '0') END,
       p.fecha_pago,
       p.id_pago,
       'Pago de servicios'
FROM pago p WHERE p.estado_pago = 'VALIDADO';
