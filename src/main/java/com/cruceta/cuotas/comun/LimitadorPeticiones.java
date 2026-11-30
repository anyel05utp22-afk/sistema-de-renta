package com.cruceta.cuotas.comun;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Limitador de peticiones por ventana deslizante (proteccion anti fuerza bruta / abuso). */
@Component
public class LimitadorPeticiones {

    private final Map<String, Deque<Long>> hist = new ConcurrentHashMap<>();

    public void exigir(String clave, int max, Duration ventana) {
        long ahora = System.currentTimeMillis();
        Deque<Long> q = hist.computeIfAbsent(clave, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst() < ahora - ventana.toMillis()) {
                q.pollFirst();
            }
            if (q.size() >= max) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Demasiados intentos. Espere unos minutos.");
            }
            q.addLast(ahora);
        }
    }
}
