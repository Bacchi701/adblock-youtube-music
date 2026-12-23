# Arquitectura

## En pocas líneas

- **`:core`**: Kotlin puro, sin Android. Contiene toda la lógica: qué se filtra, el DNS, la navegación, el
  estado de reproducción y los mensajes de la página. Se prueba con JUnit sin emulador.
- **`:app`**: Android. Pantallas (Compose + ViewModel), datos (WebView, listas, red) y servicios
  (reproducción y VPN).
- **`:macrobenchmark`**: mide el arranque y genera el Baseline Profile. No llega al teléfono del usuario.

```
:app  ──depende de──▶  :core
 ├── ui/        pantallas y ViewModels
 ├── data/      WebView, assets, red del sistema
 ├── service/   PlaybackService y AdBlockVpnService
 └── di/        AppContainer: crea y comparte los objetos
```

`:core` no puede importar nada de `:app`: si alguien lo intenta, no compila.

## Decisiones

### Kotlin y Compose, sin Rust
Ninguna medición muestra que Kotlin no alcance. La ruta más caliente (una consulta DNS) es una búsqueda en
un conjunto en memoria.

### YouTube Music se muestra con su web (WebView)
Es la parte que más memoria usa. La alternativa, un reproductor propio, exige imitar el protocolo privado
de YouTube y se rompería con cada cambio suyo.

### Dos módulos y no más
Uno solo no impide que la lógica acabe dependiendo de las pantallas. Más de dos alargan la compilación y
no aportan nada a este tamaño.

### Inyección de dependencias a mano
`AppContainer` crea cada objeto la primera vez que se usa. Hilt o Koin añadirían código y arranque para
menos de diez objetos.

### La página descansa cuando no suena nada
Para que la música siga con la pantalla apagada, el WebView se declara visible aunque no lo esté. Eso solo
hace falta mientras suena algo. Tras un margen en pausa se le informa de la visibilidad real y Chromium
frena sus temporizadores. El margen existe porque entre canción y canción hay un instante sin sonido.

### El DNS del bloqueador sigue a la red
El servidor DNS se toma de la red real (nunca de la propia VPN) y se actualiza al cambiar de Wi-Fi a datos.
Cada consulta usa un socket conectado a ese servidor, así que el sistema descarta respuestas de otro origen,
y además se comprueba que la respuesta corresponda a la pregunta. Hay un máximo de consultas en curso para
que una ráfaga no acumule memoria.

### Baseline Profile sin plugin adicional
`BaselineProfileGenerator` genera las reglas y se guardan en el repositorio. El plugin de Gradle solo
automatiza esa copia.

## Medidas

Motorola Edge 30 Fusion, Android 14, 23 de diciembre de 2026. Ambas versiones con R8 y compiladas con su
perfil. "Antes" es el commit `e944a55`.

| | Antes | Después |
|---|---|---|
| Tamaño del APK sin firmar | 1,09 MB | 1,23 MB |
| Arranque en frío, mediana de 30 | 175 ms | 174 ms |
| Memoria con música (app + página), 2 muestras | 415 y 445 MB | 404 y 424 MB |
| CPU en pausa y en segundo plano, durante 45 s, 2 muestras | 2,1 y 3,3 s | 0,25 y 0,26 s |

- El consumo en pausa es la mejora clara. La diferencia de memoria cae dentro de la variación entre muestras.
- El arranque no mejora: en este teléfono ya era rápido.
- El APK crece por las versiones nuevas de las bibliotecas.
- Con la página ya en reposo se comprobó que "reproducir" y "siguiente" funcionan desde los mandos del
  sistema.

## Bloqueo para todo el teléfono, comprobado en el celular

- Con Wi-Fi responde `127.0.0.1` a los rastreadores y deja pasar lo demás: más de 700 consultas seguidas
  sin fallos.
- Al apagar el Wi-Fi unos 50 segundos y volver a encenderlo, se recupera en la primera consulta.
- Se apaga en menos de un segundo y vuelve a filtrar al encenderlo de nuevo.

**Pendiente:** el paso de Wi-Fi a datos móviles con conexión real. El teléfono de pruebas no tenía saldo de
datos, así que ese cambio solo está cubierto por las pruebas automáticas de `UpstreamNetworks`, que
comprueban la elección de red y no el cambio en sí.
