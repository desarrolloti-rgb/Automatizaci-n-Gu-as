# Plan: asociar cada envío de Samex con su guía

Estado: en curso. Aprobado el 2026-12-01; la fase 0 cambió el diseño (ver "Resultado de la fase
0") y el usuario aprobó el nuevo el mismo día. A-04 a A-10 hechas (con A-06b, A-10b y A-10c): el
backend está completo y el lector ya corre desde el informe. El 2026-12-02 el usuario fijó el flujo:
**el jefe marca SAMEX en el portal y el informe hace el resto** (A-10b), y **la importación trae las
GD de las series 71 y 72 que despachó Santiago** (A-10c). Antes de encenderla va "Quitar del portal"
(A-16). Sigue revisar el alcance de A-11 con ese flujo, y después las pruebas por etapas.
Fecha: 2026-11-30 · Responsable: TI Calimport
Plan padre: `integracion-samex.md`. Este plan cambia su D-06 y su fase 4 (ver "Cómo encaja con lo
que existe").

Las tareas llevan el prefijo **A-** para no confundirlas con las **T-** del plan padre, que se
nombran como "Samex T-23".

## Objetivo y criterio de éxito

**El problema.** Hoy un envío de Samex queda asociado a una guía solo si el folio de la GD está
entre las referencias del envío (`EnviosExternosService.tieneElFolio`). El 2026-11-30, revisando
los envíos reales, ninguno coincidía con las guías de la app, y por eso ninguna guía Samex se sigue
ni se cierra.

**Lo que mostró la fase 0** (detalle abajo): **el folio sí está**, en el 97 % de los envíos a
clientes que salen de Santiago. Lo que falta es la guía: la app no importa esas GD. El 70 % son de
las series de Antofagasta y Concepción, y casi todas están cerradas (facturadas) antes de que salga
el camión.

**El objetivo.** Que cada envío de Samex a un cliente quede asociado a su GD:
- traer la GD a la app aunque sea de otra serie o esté cerrada, porque que Samex tenga el envío
  prueba que salió;
- cerrarla con la evidencia de Samex, como ya hace la integración;
- que lo poco que no se resuelve solo lo vea bodega.

**Criterio de éxito**, medido en la sombra (A-13, 2 semanas):
- Al menos el 90 % de los envíos a clientes que salen de Santiago quedan asociados solos. En
  noviembre lo habría logrado el 93 %: 63 de 68.
- 0 asociaciones erróneas. Bodega revisa una muestra de 10 PDF contra la guía.
- Cada envío que no se asocia aparece en bodega con su motivo.
- Sin IA y sin costo nuevo. El lector baja un informe por corrida en vez de hacer una búsqueda por
  guía.

## Resultado de la fase 0 (2026-12-01)

**A-01: cómo listar los envíos** (detalle en `Guias/samex/docs/portal.md`):
- El informe **"Reporte envios completo"** (INFORMES > Informes Predefinidos) baja en CSV todos los
  envíos de un rango de fechas, de las 7 cuentas: 47 columnas. Una semana tarda 21 s y un mes,
  82 s.
- Trae el número de envío, la fecha de emisión, el estado, la agencia de origen, la comuna de
  destino, la fecha y hora de entrega, `REF1` y **los números de documento** (`DOC 1`, `DOC 2`,
  `DOC 3`, `OTROS DOCUMENTOS`).
- **No trae** la dirección, el teléfono ni el valor declarado. Las columnas personales
  (`DESTINATARIO`, `RECIBE`, `RUT_RECEPTOR`) no se guardan.

**A-02: SAP** (CALIMPORT_TEST, solo lectura, `spike/claves_sap_test.py`):
- **Todas las series de GD comparten una sola numeración de folio tributario** (prefijo 52): 11
  STGO, 71 ANT, 72 CCP, 73 PMO y 78 AUX. En abril de 2025 iban por el 297.000 y en noviembre de
  2026, por el 312.000.
- TEST es copia de abril de 2025. Las guías creadas ahí después tienen folios propios (212, 228,
  234…), así que **una guía de TEST no puede coincidir nunca con un envío real de Samex**.
- Cada serie despacha desde su bodega: 11 desde `STGO`, 71 desde `ANT`, 72 desde `CCP-VTA` y 73
  desde `PMO`.
- La GD trae `DocTotal`, `VatSum`, `NumAtCard` y `FederalTaxID`. Sus líneas no apuntan a la factura
  (`TargetAbsEntry` no existe en Service Layer) y su base es la oferta (tipo 23). No hacen falta:
  la llave es el folio.

**A-03: los envíos de noviembre contra PRODUCTIVO** (solo lectura, `spike/folios_productivo.py`,
`gd_samex_productivo.py` y `validar_comuna.py`; los datos quedan en `spike/salida/`, fuera de git):

| Envíos de noviembre: 108 | Cuántos | Qué traen |
|---|---|---|
| A clientes, que salen de Santiago | 68 | **66 con el folio de su GD** (64 con una GD, 2 con dos); 2 sin un folio que exista |
| Traslados entre sucursales | 31 | Números 31xxxx que **no son DeliveryNotes** (deben ser transferencias de stock): no son de la app |
| A clientes, que salen de otra sucursal | 9 | Concepción (6), Puerto Montt (2) y Antofagasta (1) |

| Las 72 GD encontradas | Serie 11 (STGO) | Serie 71 (ANT) | Serie 72 (CCP) |
|---|---|---|---|
| GD | 22 | 15 | 35 |
| Cerradas (facturadas) | 21 | 15 | 34 |
| El pie nombra SAMEX | 1 | 6 | 31 |
| `U_EstadoLog` / `U_Despachador` | vacíos | vacíos | vacíos |

- **El folio es una llave real**: la comuna de destino de Samex aparece en la dirección o el pie
  de la GD en 69 de las 72. Las 3 que no calzan son de la serie 11 y parecen la misma comuna
  escrita distinto (TILTIL, SAN CLEMENTE, SAN FRANCISCO DE MOSTAZAL).
- **La GD es de 0 a 4 días antes del envío**: el mismo día, 33; un día antes, 30; tres días antes,
  8; cuatro días antes, 1.
- **Junto al folio** suele venir la OC del cliente (de 4 a 8 dígitos) o el folio de su factura
  (600xxx).
- **Por qué "ninguno coincide"**:
  - 50 de las 72 GD son de las series 71 y 72, que la sincronización no trae (filtra la serie 11
    con `GUIAS_SYNC_FILTRO_EXTRA`, a confirmar en producción).
  - 70 de las 72 están cerradas, y hasta el 2026-11-30 la sincronización exigía guías abiertas.
  - Las del pie SAMEX se saltan (`GUIAS_SYNC_TRANSPORTISTAS_EXTERNOS`).
  - Si además se comparó contra `/gd-prueba/`, sus guías son de TEST y no pueden coincidir.
- **Un envío puede llevar dos GD** (2 de 68): "un envío es una guía" no siempre se cumple.

**Puerta G-0**: se cumplieron las dos primeras condiciones:
- La GD verdadera no está en la app en mucho más del 5 % de los casos → primero hay que traerla.
- Una llave (el folio de la GD) resuelve el 97 % → no hace falta puntaje.

**Lo que se planteó antes de la fase 0** (un asociador con puntaje por monto, teléfono, comuna y
nombre, y Gemini como desempate) **no se construye**. Queda como opción (A-15), por si el porcentaje
sin folio crece.

## Alcance

- Incluye:
  - El lector **baja el informe de Samex** de una ventana de días y manda al backend solo las
    columnas que no son personales.
  - El backend **busca en SAP, por folio, la GD** que nombra cada envío, de cualquier serie y
    aunque esté cerrada. La trae a la app, la marca SAMEX y la asocia al envío, después de
    comprobar fecha, comuna y origen.
  - Lo que no se resuelve solo (sin folio, comuna distinta, guía asignada a un repartidor, folio en
    dos envíos) queda en "Samex: revisar".
  - **Un envío puede ser de varias guías.**
  - El estado y la hora de entrega salen del informe; el PDF, como hoy.
  - Encendido por etapas.
- No incluye (por ahora):
  - Traslados entre sucursales: no son GD de clientes; se cuentan y se ignoran.
  - Envíos que Samex recibió en otra agencia (Concepción, Puerto Montt, Antofagasta): se cuentan y
    se ignoran. Ver la pregunta 3.
  - IA, OCR o un asociador con puntaje.
  - Correo al cliente (Samex T-29).

## Contexto técnico

**Lo que ya existe**, leído del código el 2026-11-30:
- **`EnviosExternosService`**: `pendientes` → `registrar` → `guardarEvidencia` → cierre (solo en
  modo `cerrar`).
  - `aplicar` exige el folio entre las referencias, salvo con `fijado_a_mano`.
  - `envio_externo` (V13, V14) tiene una fila por guía, y `numero` es **único por transportista**:
    hoy un envío no puede ser de dos guías.
- **`GuiaSyncService`** pide `DeliveryNotes` con `GUIAS_SYNC_FILTRO_EXTRA`, `U_EstadoLog` en P o
  vacío, y desde hoy también las cerradas cuyo pie dice despacho (rama
  `fix/sync-guias-cerradas`).
  - Salta las del pie SAMEX con `GUIAS_SYNC_TRANSPORTISTAS_EXTERNOS`.
  - `mapear` arma la `GuiaSap` y `GuiaService.sincronizarDesdeSap` es idempotente por `DocEntry`.
  - Una guía creada con `U_Despachador = SAMEX` ya llega marcada y recibida, y avisa `T` a SAP.
- **El lector** (`Guias/samex`) hoy busca cada guía por su folio en el portal (Samex T-12 a T-15).
  Todavía no se ejecuta en GCP (Samex T-16).

**Comandos**:
- Backend: `./mvnw test` (ver `CLAUDE.md` por la tilde de la ruta).
- Lector: `pytest -q` y `ruff check .`.
- Frontend: `pnpm test`.

## Respuestas a las preguntas del encargo

1. **Qué datos sirven para cruzar.** **El folio de la GD**, que el jefe de bodega escribe en el
   envío y el informe trae en `DOC 1` o `DOC 2`, comprobado en SAP como `FolioNumber` de una
   DeliveryNote. Se acompaña de tres controles baratos: la fecha (la GD, de 0 a 7 días antes), la
   comuna de destino y la agencia de origen.
   - El cliente, el RUT, la dirección, el teléfono, los bultos y el peso no hacen falta.
   - La dirección y el teléfono, además, no vienen en el informe.
2. **Qué tipo de agente conviene.** **Ninguno con IA.** El cruce es determinista: un número que se
   busca en SAP. Un asociador con puntaje o Gemini serían más caros de construir y de explicar, para
   el 3 % que queda sin folio, que bodega resuelve a mano en segundos. La comparación que se hizo
   antes de medir está en la sección siguiente, por si ese 3 % crece.
3. **Cómo encaja con lo que existe.** Ver "Cómo encaja con lo que existe": el ciclo de hoy
   (estado, PDF y cierre) no cambia. Cambian el punto de partida (el informe, no la guía), la
   importación (por folio, de cualquier serie) y que un envío pueda tener varias guías.
4. **Tareas chicas con criterios de aceptación**: ver "Tareas".

## Decisiones

### D-01 No hace falta un agente con IA
- **Opciones**:
  1. Reglas con puntaje (monto, teléfono, comuna, nombre).
  2. Gemini que decide.
  3. Reglas y Gemini como desempate.
  4. El folio de la GD como llave, más tres controles.
- **Elegida**: la 4.
- **Por qué**: la fase 0 mostró que el folio está en el 97 % de los envíos y que lleva a la GD
  correcta (la comuna calza en el 96 %, y el resto parece escrita distinto).
  - Las opciones 1 a 3 se pensaron para el caso en que el folio no estuviera. Ahora solo servirían
    para el 3 %, y ese 3 % lo resuelve bodega con "Fijar número".
  - Antes de medir se compararon así:

    | | Reglas con puntaje | Gemini decide | Reglas y Gemini |
    |---|---|---|---|
    | Costo | US$0 | Centavos al mes | Centavos al mes |
    | Cómo se explica | Señal por señal | Un texto generado | Señales más una nota |
    | Cómo se prueba | Tests deterministas | Evaluación estadística | Las dos |
    | Infraestructura | Nada | `roles/aiplatform.user` para `guias-vm` [Owner] | Lo mismo |
    | Datos que necesita | Dirección, teléfono, valor declarado, que hay que leer del detalle | Lo mismo | Lo mismo |

### D-02 Partir del informe de Samex y no de la guía
- **Opciones**:
  1. Seguir buscando cada guía por su folio en el portal (hoy).
  2. Bajar el "Reporte envios completo" y resolver en el backend.
- **Elegida**: la 2.
- **Por qué**:
  - La guía de un envío Samex casi nunca está en la app, así que no hay qué buscar.
  - Un CSV por corrida (20 a 80 s) reemplaza una búsqueda de ~10 s por guía.
  - El CSV ya trae el estado y la hora de entrega: el detalle del envío ya no hace falta. El portal
    se sigue usando solo para bajar el PDF.
- **Ventana**: el lector pide los envíos emitidos en los últimos `SAMEX_DIAS_INFORME` días (21 por
  defecto). Una guía asociada cuyo envío sale de la ventana se sigue buscando por número, como hoy.

### D-03 Traer la GD por su folio, de cualquier serie
- **Qué**: el backend pide a SAP las `DeliveryNotes` con esos `FolioNumber`, no anuladas, sin
  filtro de serie ni de abierta o cerrada.
  - Las pasa por el mismo `mapear` y `sincronizarDesdeSap` de la sincronización: una guía ya
    importada se refresca, no se duplica.
- **Por qué**: que Samex tenga un envío con ese folio prueba que la GD salió por Samex. Los filtros
  de la sincronización existen para no traer ventas que nadie despacha, y acá esa duda no existe.
- **Límite**: solo envíos que Samex recibió en una agencia de `GUIAS_SAMEX_AGENCIAS_ORIGEN`
  (`SANTIAGO` por defecto). Los de Concepción o Puerto Montt son de esas sucursales, que no usan la
  app.
- **No se toca** una GD con `U_EstadoLog` en T, E o R escrito por otro (no está en P ni vacía), ni
  una guía ya resuelta en la app.

### D-04 La guía que nombra un envío queda marcada SAMEX sola
- **Qué**: al traerla o encontrarla, la guía queda con `transportista = SAMEX`, recibida a la hora
  de emisión del envío, y a SAP va `T` con SAMEX. Es lo mismo que hoy pasa con
  `U_Despachador = SAMEX` desde SAP.
- **Por qué**: el envío lo creó el jefe de bodega en el portal; marcarla otra vez en la app es
  repetir esa decisión. Bodega la puede cambiar igual que hoy.
- **Excepción**: si la guía ya está en la app **asignada a un repartidor o a otro transportista**,
  no se cambia: queda en "Samex: revisar" ("Samex tiene el envío N para esta guía, asignada a X").

### D-05 Cuándo se asocia solo
Se asocia solo, como `ASOCIADO`, cuando se cumple **todo**:
1. un número del envío es el `FolioNumber` de **exactamente una** DeliveryNote no anulada;
2. la GD tiene fecha entre 7 días antes de la emisión del envío y el mismo día;
3. la agencia de origen está en `GUIAS_SAMEX_AGENCIAS_ORIGEN`;
4. la comuna de destino de Samex aparece en la dirección, la dirección del pie o el pie de la GD,
   sin tildes ni puntuación;
5. ese folio no lo nombra otro envío de la ventana.

Si falla la 4 o la 5, la GD queda propuesta y bodega confirma: así un folio mal tipeado que da con
otra GD no se cierra solo. Si falla la 1, la 2 o la 3, el envío queda "sin guía", con el motivo.

### D-06 Un envío puede ser de varias guías
- **Qué**: se reemplaza `uq_envio_externo_numero` (único por transportista y número) por un índice
  no único.
  - Cada guía sigue teniendo una sola fila (`uq_envio_externo_guia`).
  - El PDF de ese envío cierra todas sus guías.
- **Por qué**: 2 de 68 envíos de noviembre llevaban dos GD.
- **El riesgo que cuidaba la restricción** (dos guías con el mismo envío por error) lo cubre ahora
  D-05: cada guía entra porque su propio folio está en ese envío. "Fijar número" a mano sigue
  rechazando un número que ya es de otra guía, salvo que bodega lo confirme.

### D-07 Encendido por etapas
- **`GUIAS_SAMEX_IMPORTAR`** (nuevo, `false` por defecto):
  - con `false`, el backend guarda el informe y anota qué haría con cada envío (qué GD, qué
    control falló), **sin traer guías ni escribir en SAP**: es la sombra;
  - con `true`, trae, marca y asocia.
- **`GUIAS_SAMEX_MODO`**, el que ya existe, sigue decidiendo si se cierra (`registrar` o `cerrar`).
- **Por qué**: traer GD de las series 71 y 72 y escribirles `T` en SAP es nuevo, y conviene verlo
  antes con datos reales sin consecuencias.

### D-08 Qué se guarda del informe
- **Una fila por envío** en `envio_portal`:
  - número, emisión, agencia de origen, comuna de destino, servicio, `REF1`, los números de
    documento, estado, fecha y hora de entrega y bultos;
  - y lo que se decidió: `GUIA`, `PROPUESTA`, `SIN_GUIA`, `TRASLADO` u `OTRA_AGENCIA`, con su
    motivo y la guía o guías.
- **No se guarda** destinatario, quien recibe ni RUT: el lector los descarta al leer el CSV. Por
  eso no hace falta una purga.

## Cómo encaja con lo que existe

| Pieza de hoy | Qué cambia |
|---|---|
| `ResultadoEnvio` (`NO_ENCONTRADO`, `CONFLICTO`, `ASOCIADO`) | Nada |
| `envio_externo.numero` único por transportista | Pasa a índice no único (D-06) |
| `envio_externo.fijado_a_mano` | Nada: lo que confirma bodega queda ahí (A-06 descartó `asociado_por`) |
| `aplicar` y la búsqueda por número | Siguen para las guías cuyo envío salió de la ventana del informe |
| La búsqueda por folio del lector (`buscar_guia`) | Se retira: el informe la reemplaza |
| `pendientes` | Solo las asociadas cuyo envío ya no está en la ventana |
| `guardarEvidencia` | Busca todas las guías del envío y las cierra juntas |
| `GuiaSyncService` y sus filtros | No cambian; la importación por folio usa `mapear` y `sincronizarDesdeSap`, sin los filtros |
| `GUIAS_SYNC_TRANSPORTISTAS_EXTERNOS` | Vacía por defecto desde A-10b: las guías del pie SAMEX entran al portal y el jefe las marca |
| "Fijar número" | Sigue; resuelve a mano el 3 % sin folio |
| Bloque "Samex: revisar" | Suma los envíos sin guía y las propuestas |

**Plan padre**:
- Su **D-06** ("partir de la guía") queda reemplazada por D-02 de este plan.
- Su **D-10** ("decide bodega") se mantiene, pero el envío creado por bodega en el portal ya cuenta
  como esa decisión (D-04).
- **T-22** (el portal en seco) es A-10 de este plan.
- **T-23** (la sombra) es A-13.
- **T-24** (encender el cierre) y **T-25** (la carga inicial) son A-14, después de la sombra.

**La regla de oro** (ninguna guía se cierra con el PDF de otra) se cumple así:
- Solo se asocia solo con los cinco controles de D-05; si no, decide bodega.
- El cierre sigue exigiendo que la página 1 del PDF nombre ese envío (Samex T-12).
- Una guía resuelta no se toca nunca.

## Supuestos

- El jefe de bodega sigue escribiendo el folio de la GD en el envío: lo hizo en el 97 % de
  noviembre.
- `NOMBRE AG. ORIGEN = SANTIAGO` identifica lo que despacha la bodega de Santiago.
- Los traslados entre sucursales no son DeliveryNotes y no le importan a la app.
- El informe de Samex mantiene sus columnas. Si cambian, el lector falla con `PortalCambio` y suena
  la alerta.
- Escribir `U_EstadoLog` y `U_Despachador` en GD de las series 71 y 72 no molesta a esas
  sucursales (pregunta 2).

## Preguntas abiertas

1. **¿Qué filtro de serie tiene producción (`GUIAS_SYNC_FILTRO_EXTRA` en `/opt/guias/.env`)?**
   *Por defecto: `Series eq 11`, según `CLAUDE.md`.*
2. **¿Pueden entrar a la app, marcadas SAMEX y con `T`/`E` en SAP, las GD de Antofagasta (71) y
   Concepción (72) que salen por Samex desde Santiago?** Son el 70 % de los envíos.
   **Respondida por el usuario el 2026-12-02: sí, si salen desde Santiago; las que no correspondan se
   sacan del portal** (A-10c y A-16).
3. **¿Y los envíos que Samex recibe en otras agencias (Concepción, Puerto Montt)?**
   *Por defecto: no; se cuentan y se ignoran.*
4. **¿Una guía que aparece en el informe de Samex queda marcada SAMEX sola (D-04)?**
   *Por defecto: sí; bodega la puede cambiar.*
5. **¿Desde qué fecha se toman los envíos al encender?** Los de noviembre ya están casi todos
   entregados, y cerrarlos escribe `E` en SAP.
   *Por defecto: desde el día en que se enciende; noviembre se decide en Samex T-25.*

Las tres siguientes son de la revisión de A-04 a A-06 (2026-12-01):

6. **¿Se puede editar un envío en el portal de Samex?** Si se puede, corregir allá un folio mal
   tipeado debería volver a clasificar el envío. Hoy la decisión no se recalcula: un envío que quedó
   `SIN_GUIA` se queda así.
   *Por defecto: no se recalcula; bodega usa "Fijar número".*
7. **¿Una guía que ya está en la app, y que alguien dejó en E o R en SAP sin pasar por ella, se
   toca?** D-03 dice que no, pero hoy `U_EstadoLog` solo se revisa en las GD que no están en la app.
   *Por defecto: se aplica la misma regla, solo si la guía está sincronizada (hecho en A-06b).*
8. **¿El detalle del envío en el portal muestra el folio entre sus referencias?** La búsqueda por
   número (`registrar`) lo exige. Si no lo muestra, deja en `CONFLICTO` lo que el informe asoció.
   **Respondida en A-10 (2026-12-02): sí.** En 8 envíos de 8, cada número de documento del informe
   está, exacto, entre las referencias del detalle.

## Riesgos

| Riesgo | Probabilidad | Impacto | Mitigación |
|---|---|---|---|
| Un folio mal tipeado da con otra GD real | Baja | Alto | La fecha (0 a 7 días) y la comuna tienen que calzar; si no, decide bodega |
| Escribir `T` o `E` en GD de otras sucursales choca con su proceso | Media | Medio | Pregunta 2; la primera semana de la sombra (A-13) no escribe en SAP |
| El jefe deja de escribir el folio | Baja | Medio | "Samex: revisar" lo muestra; queda A-15 como plan B |
| Samex cambia el informe (columnas, formato) | Media | Alto | Columnas por nombre; si falta una, `PortalCambio` y alerta |
| El informe tarda o el portal se cae | Media | Bajo | La corrida termina en 0 con aviso y se reintenta la hora siguiente |
| Comunas escritas distinto ("TILTIL", "TIL TIL") | Media | Bajo | Van a bodega como propuesta; se agregan alias si se repiten |
| Una GD de otra serie que la app no sabe mostrar (dirección, pie) | Baja | Bajo | Pasa por el mismo `mapear` que las de la serie 11 |
| **Migraciones en dos ramas**: `fix/sync-guias-cerradas` trae V20 y esta rama V16 a V19. Si una base recibe V20 primero, Flyway rechaza después V16 a V19 (están debajo de la última aplicada) y la app no arranca | Media | Alto | Juntar las dos ramas antes de desplegar cualquiera y desplegarlas juntas; si V20 ya se aplicó en alguna base, renumerar las de esta rama por encima. Visto el 2026-12-02 |
| El jefe quita una guía que sí correspondía (A-16) | Baja | Bajo | Confirmar su envío en "Samex: revisar" la devuelve al portal |

**Costo**: ninguno nuevo. Un informe por corrida reemplaza las búsquedas por guía, y no hay IA.

## Tareas

### Fase 0: spikes (hechos)

- [x] **A-01 Cómo listar los envíos y qué trae cada uno** · S · Hecha el 2026-12-01.
  - **Resultado**: el "Reporte envios completo" en CSV (sección "Listar los envíos" de
    `samex/docs/portal.md`). `spike/explorar.py` suma los modos `envios-estructura` y
    `envios-informe <desde> <hasta>`.
  - [x] `portal.md` dice qué fuente usar, con qué columnas y con qué límites.
  - [x] Tiempos medidos: 21 s una semana y 82 s un mes.
  - [x] Lo que tiene datos de clientes quedó en `spike/salida/`, fuera de git.
- [x] **A-02 Claves de SAP de una GD (TEST)** · S · Hecha el 2026-12-01.
  - **Resultado**: `spike/claves_sap_test.py`. Series y numeración de GD y facturas; los campos de
    la cabecera existen; `TargetAbsEntry` no existe en las líneas. Ya no hace falta, porque la llave
    es el folio.
- [x] **A-03 Muestra contra PRODUCTIVO** · M · Hecha el 2026-12-01, con 108 envíos (el plan pedía
  30).
  - **Resultado**: `spike/folios_productivo.py`, `gd_samex_productivo.py` y `validar_comuna.py`.
    Los números están en "Resultado de la fase 0".
  - **Diferencia con lo planeado**: la verdad no se tomó de las fotos de los PDF. Se tomó de que el
    número sea el `FolioNumber` de una GD de fechas compatibles y que vaya a la misma comuna (69 de
    72). La muestra de fotos queda para la sombra (A-13).
  - **No hay conjunto dorado**: sin puntaje no hace falta. Los tests usan casos escritos a mano.

### Fase 1: backend

- [x] **A-04 Recibir el informe de Samex** · M · Depende de: — · Hecha el 2026-12-01, sin commit.
  - **Resultado**: `V16__envio_portal.sql`, `EnvioPortal`, `EnvioPortalRepository`,
    `InformeEnviosService.recibir` y `POST /api/integraciones/samex/informe`. Tests: 8 en
    `InformeEnviosServiceTest` y 2 nuevos en `IntegracionSamexControllerTest`. Suite completa: 698
    tests y 0 fallas.
  - **Ajustes**:
    - `resultado` y `motivo` **no van en V16**: los agrega A-05 en su migración, cuando hay quien los
      llene.
    - La respuesta es `{recibidos, nuevos, descartados}`; `necesitanEvidencia` la suma A-06, cuando
      ya hay envíos asociados.
    - `GUIAS_SAMEX_IMPORTAR` también lo agrega A-06: recibir el informe no toca guías en ningún modo
      (hay un test que lo comprueba).
    - Las fechas llegan como texto ISO y se leen fila por fila, para que una ilegible descarte solo
      esa fila. Un número de documento que no es `[A-Za-z0-9-]` no se guarda.
    - Si el JSON trae un campo de más (por ejemplo `destinatario`), se ignora y no se guarda.
  - **Sabido**: dos corridas del lector al mismo tiempo podrían insertar el mismo envío y una
    respondería 500 por la restricción única. Esa corrida se repite a la hora siguiente.
  - **Qué** (lo planificado):
    - Migración `V16__envio_portal.sql` (D-08): una fila por envío, con `transportista` y `numero`
      únicos juntos, sus columnas, `resultado`, `motivo`, `primera_vez` y `ultima_vez`.
    - `POST /api/integraciones/samex/informe` (rol `INTEGRACION`) recibe las filas ya reducidas por
      el lector y las guarda; si un envío ya existe, lo refresca.
    - Responde `{necesitanEvidencia: [numeros]}`, como el `envios` de hoy.
  - **Criterios de aceptación**:
    - [x] Mandar dos veces el mismo informe deja una fila por envío, con lo último.
    - [x] Una fila inválida (sin número, una fecha ilegible) se descarta con motivo sin tumbar el
      resto.
    - [x] Con el JWT de bodega → 401; con el token del lector → 200.
    - [x] Con `GUIAS_SAMEX_IMPORTAR=false` no se crea ni cambia ninguna guía.
  - **Cómo verificar**: `mvnw test -Dtest=IntegracionSamexControllerTest,InformeEnviosServiceTest`.

- [x] **A-05 Buscar la GD por folio y decidir** · M · Depende de: A-04 · Hecha el 2026-12-01, sin
  commit.
  - **Resultado**:
    - Código: `SapClient.fetchGuiasPorFolio`, `ClasificadorEnvios` (las reglas, lógica pura),
      `ClasificacionEnviosService`, `DecisionEnvio`, `V17__decision_del_envio_portal.sql` y la
      propiedad `guias.samex.agencias-origen` (`GUIAS_SAMEX_AGENCIAS_ORIGEN`, `SANTIAGO` por
      defecto).
    - Tests: 21 en `ClasificadorEnviosTest`, 7 en `ClasificacionEnviosServiceTest` y 5 nuevos en
      `SapClientTest`. Suite completa: 731 tests y 0 fallas.
    - **Prueba de mutación**: con la comuna como subcadena (no como palabra completa) y sin mirar
      los folios repetidos, fallan los 3 tests que lo cuidan.
  - **Ajustes**:
    - La columna se llama **`decision`** (enum `DecisionEnvio`), no `resultado`, para no
      confundirla con `envio_externo.resultado`. Suma `folios_gd` (los folios de las GD que la
      sostienen) y `decidido_en`.
    - `POST .../informe` clasifica después de guardar y responde además `clasificados` (cuántos por
      decisión) y `sinClasificar` (los que quedaron porque SAP no respondió).
    - La comuna se compara como palabra completa, sin alias. Las 3 de noviembre escritas distinto
      ("TILTIL", "SAN CLEMENTE", "SAN FRANCISCO DE MOSTAZAL") quedarían como propuesta.
    - Si un folio nuevo ya estaba en un envío decidido `GUIA`, ese envío también pasa a
      `PROPUESTA`. **A-06 tiene que respetar una asociación que ya exista**: pasar a propuesta no
      la deshace.
    - Con los UDF encendidos, la consulta por folio pide también `U_EstadoLog`, para A-06.
    - Una GD fuera de fecha junto a otra que sirve se ignora sin motivo (suele ser una OC).
  - **No probado contra SAP real**: la consulta por folio se probó contra el Service Layer falso. El
    spike de A-03 hizo lo mismo contra PRODUCTIVO; la prueba real es A-12.
  - **Qué** (lo planificado):
    - `SapClient.guiasPorFolio(folios)`: `DeliveryNotes` con `FolioNumber eq …` en lotes de 15, no
      anuladas, con el mismo `$select` de la sincronización. Los folios son números validados: no
      entra texto del portal en la consulta.
    - Por cada envío, los controles de D-05. El resultado queda en `envio_portal`: `GUIA`,
      `PROPUESTA`, `SIN_GUIA`, `TRASLADO` u `OTRA_AGENCIA`, con su motivo. La migración `V17` agrega
      esas dos columnas (A-04 las dejó fuera de V16).
    - Un envío sin ningún número que sea DeliveryNote y con `REF1` de traslado → `TRASLADO`.
    - Normalizar la comuna: sin tildes, mayúsculas, sin puntuación ni espacios dobles.
  - **Criterios de aceptación** (test primero, uno por control: normal, borde y error):
    - [x] Folio de una GD, en fecha, origen Santiago y misma comuna → `GUIA`.
    - [x] Comuna distinta → `PROPUESTA`; folio nombrado por dos envíos → `PROPUESTA` en los dos.
    - [x] GD 8 días antes o después del envío, folio inexistente o anulado → `SIN_GUIA` con motivo.
    - [x] Origen Concepción → `OTRA_AGENCIA`; un traslado → `TRASLADO`.
    - [x] Un envío con dos folios válidos → `GUIA` con las dos guías.
    - [x] Con SAP caído, la corrida deja los envíos sin decidir y los retoma en la siguiente, sin
      lanzar.
  - **Cómo verificar**: `mvnw test -Dtest=ClasificadorEnviosTest,ClasificacionEnviosServiceTest,SapClientTest`.

- [x] **A-06 Traer, marcar y asociar** · M · Depende de: A-05 · **Dividida el 2026-12-01**: lo de
  un envío con varias guías pasó a A-06b, porque junto pasaba largo las ~400 líneas. Hecha el
  2026-12-01, sin commit.
  - **Resultado**:
    - `AsociacionEnviosService.asociar`, `GuiaSyncService.importarSinFiltros`,
      `GuiaService.marcarPorEnvioExterno`, `EnviosExternosService.asociarDesdeInforme` y la
      propiedad `guias.samex.importar` (`GUIAS_SAMEX_IMPORTAR`, `false`).
    - `POST .../informe` asocia después de clasificar y responde además `asociadas`, `importadas`,
      `aPropuesta` y `necesitanEvidencia`.
    - Tests: 11 en `AsociacionEnviosServiceTest` y 2 en `GuiaServiceTest`. Suite completa: 744 tests
      y 0 fallas.
    - **Prueba de mutación**: si se importa una GD que otro tomó en SAP, o se ignora el interruptor
      apagado, fallan los 2 tests que lo cuidan.
  - **Defensa en dos capas**: lo que bodega decidió (repartidor, otro transportista) se revisa antes
    de marcar para darle el motivo a bodega, y `marcarPorEnvioExterno` lo vuelve a revisar (409) por
    si cambió entre medio.
  - **No probado contra SAP real**: con los UDF apagados (los tests), el empuje no sale y la guía
    queda sin sincronizar. Que llegue `T`/SAMEX se comprueba con `EstadoLogistico` y en A-12.
  - **Qué queda en A-06**:
    - `GUIAS_SAMEX_IMPORTAR` (`false` por defecto). Apagado, no hace nada: lo decidido queda anotado
      en `envio_portal` (A-05).
    - Encendido, después de cada informe, para los envíos `GUIA` de los últimos 60 días sin asociar:
      busca la GD en SAP por folio, la importa con el `mapear` de la sincronización
      (`GuiaSyncService.importarSinFiltros`), la marca SAMEX, recibida a la hora de emisión del
      envío, y la asocia en `envio_externo` (`EnviosExternosService.asociarDesdeInforme`).
    - Lo que no se puede pasa a `PROPUESTA` con el motivo: la guía tiene repartidor u otro
      transportista, ya está resuelta, la GD está en T, E o R en SAP sin estar en la app, o la guía
      ya tiene otro envío.
    - **Un envío con dos o más guías queda como `PROPUESTA`** hasta A-06b.
    - Refresca el estado y la fecha de entrega de las guías ya asociadas (aunque su envío haya
      pasado a propuesta) y responde `necesitanEvidencia` en `informe`.
    - Si SAP no responde, no lanza: se intenta en el informe siguiente.
  - **Ya no hace falta `asociado_por`**: el folio está entre las referencias del envío, así que
    `aplicar` lo encuentra al buscar por número, y lo que confirma bodega queda en `fijado_a_mano`.
  - **Qué** (lo planificado), solo con `GUIAS_SAMEX_IMPORTAR=true`:
    - Cada GD de un envío `GUIA` pasa por `mapear` y `sincronizarDesdeSap`, sin los filtros de la
      sincronización.
    - Si la guía no tiene despacho, queda con `transportista = SAMEX`, recibida a la hora de
      emisión del envío y `sincronizada = false` (D-04). Si tiene repartidor u otro transportista,
      no se toca y el envío pasa a `PROPUESTA` con ese motivo.
    - `envio_externo` queda `ASOCIADO` con el número, el estado y la fecha de entrega del informe,
      y `asociado_por = FOLIO`.
    - Migración `V18`: `envio_externo.asociado_por`, y el índice de `numero` pasa a no único
      (D-06).
    - `GUIAS_SAMEX_IMPORTAR` (D-07), y `necesitanEvidencia` en la respuesta de `informe`.
    - `guardarEvidencia` cierra todas las guías del envío; `cerrarSiCorresponde` sigue igual por
      guía.
    - Confirmar una `PROPUESTA` reusa lo mismo con `asociado_por = BODEGA`.
  - **Criterios de aceptación**:
    - [x] Una GD de la serie 72, cerrada, entra a la app marcada SAMEX, y el empuje a SAP lleva `T`
      y SAMEX.
    - [x] Repetir el informe no duplica guías ni cambia la hora de recepción.
    - [x] Una guía con repartidor no cambia, y el envío queda en `PROPUESTA` con el motivo.
    - [x] Una guía ENTREGADA o RECHAZADA, o una GD con `U_EstadoLog` T, E o R escrito por otro, no
      se toca.
    - [x] (A-06b) Con `cerrar`, un envío de dos guías con PDF cierra las dos, con el mismo PDF y la hora de
      Samex.
    - [x] Con `GUIAS_SAMEX_IMPORTAR=false`, nada de lo anterior pasa, pero el resultado queda
      anotado.
  - **Cómo verificar**:
    `mvnw test -Dtest=AsociacionEnviosServiceTest,EnviosExternosServiceTest,GuiaServiceTest`.

- [x] **A-06b Un envío con varias guías** · S · Depende de: A-06 · Hecha el 2026-12-01.
  - **Resultado**:
    - `V18__envio_externo_de_varias_guias.sql`; `findByTransportistaAndNumero` devuelve una lista.
    - En `EnviosExternosService`, `motivoParaNoCompartir` y `duenasDelEnvio`, que usan `aplicar`,
      `asociarDesdeInforme` y `fijarNumero`. `guardarEvidencia` deja un mismo PDF para todas.
    - En `AsociacionEnviosService.asociarEnvio`, el envío entero o nada.
    - Tests: 5 nuevos en `EnviosExternosServiceTest` y 5 en `AsociacionEnviosServiceTest` (uno
      reemplaza al de "propuesta hasta A-06b"). Suite completa: 772 tests y 0 fallas.
    - **Prueba de mutación**: desactivando compartir solo si nombra a todas, el envío entero o nada
      y la pregunta 7, fallan los tests que los cuidan.
  - **La regla del envío compartido**: un envío es de varias guías solo si sus referencias nombran
    el folio de esta guía y el de cada una de sus **dueñas** (asociadas, o fijadas por bodega). Una
    búsqueda sin resolver conserva el último número que vio, pero no la hace dueña. Antes, por la
    restricción única, bloqueaba a cualquier otra guía.
  - **Test reescrito**: `unEnvioQueYaEsDeOtraGuiaEsConflicto` fijaba la regla vieja (un envío que
    nombra dos folios era conflicto para la segunda). Ahora es `unEnvioConLosFoliosDeDosGuiasEsDeLasDos`,
    y el conflicto que queda (otra guía que el envío no nombra) tiene su propio test.
  - **Envío entero o nada**: primero se revisan todas sus GD; si una no se puede, el envío va a
    propuesta y ninguna se trae ni se marca. Un envío queda resuelto cuando todos sus folios tienen
    su guía asociada a él; que otra guía tenga el número no alcanza.
  - **Pregunta 7**: hecha con su respuesta por defecto. Solo se aplica si la guía está sincronizada:
    si no, lo que dice SAP puede ser lo último que la app le mandó.
  - **Qué** (lo planificado):
    - Migración `V18`: `uq_envio_externo_numero` pasa a un índice no único (D-06).
    - `EnvioExternoRepository.findByTransportistaAndNumero` devuelve una lista. `aplicar`,
      `fijarNumero` y `asociarDesdeInforme` aceptan otra guía con el mismo número solo si su propio
      folio está entre las referencias de ese envío.
    - `guardarEvidencia` guarda el PDF una vez y lo deja en todas las guías del envío; con `cerrar`,
      las cierra todas.
    - Un envío `GUIA` con varios folios se asocia entero.
    - Pregunta 7 (revisión P-02): una guía que ya está en la app, pendiente y sin dueño, cuya GD
      alguien dejó en E o R en SAP, tampoco se marca: va a propuesta, como la que no está en la app.
  - **Criterios de aceptación**:
    - [x] Un envío con dos guías las asocia a las dos, y con `cerrar` y el PDF las cierra a las dos,
      con el mismo PDF y la hora de Samex.
    - [x] "Fijar número" sigue rechazando un número que es de otra guía.
  - **Cómo verificar**: `mvnw test -Dtest=EnviosExternosServiceTest,AsociacionEnviosServiceTest`.

- [x] **A-07 Lo que ve bodega** · S · Depende de: A-05 · Hecha el 2026-12-01; el contrato lo aprobó
  el usuario antes de editar.
  - **Resultado**:
    - `RevisionEnviosService`, `DecisionEnvio.DESCARTADO`, `V19__envio_confirmado_por_bodega.sql`,
      `ConfirmarEnvioRequest` y los dos endpoints nuevos en `EnvioExternoController`.
    - Tests: 11 en `RevisionEnviosServiceTest`, 5 nuevos en `EnvioExternoControllerTest` y 1 en
      `AsociacionEnviosServiceTest`. Suite completa: 789 tests y 0 fallas.
    - **Prueba de mutación**: sin dejar fijada la asociación confirmada, o sin validar el folio de
      bodega, fallan los tests que lo cuidan.
  - **El contrato** (lo usa A-11):
    - `GET /api/envios-externos` mantiene `ultimaBusqueda`, `porBuscar` y `envios`, y suma `informe`,
      con estos campos:
      - `ultimoInforme`;
      - `porRevisar`: los `PROPUESTA` y `SIN_GUIA` de los últimos 60 días, los más viejos primero.
        Cada uno trae `numero`, `fechaEmision`, `agenciaOrigen`, `comunaDestino`, `referencia`,
        `documentos`, `estadoPortal`, `fechaEntrega`, `decision`, `motivo`, `foliosGd` y
        `confirmadoPorBodega`;
      - `traslados` y `deOtraAgencia`.
    - `POST /api/envios-externos/{numero}/confirmar {folio?}` responde el envío en `GUIA`.
    - `POST /api/envios-externos/{numero}/descartar` lo responde en `DESCARTADO`.
    - Errores: 404 si el envío no existe; 409 si no está por revisar; 400 si falta el folio o no
      puede ser uno.
  - **Desvío aprobado**: confirmar recibe **un folio, no un `guiaId`**. La GD de una propuesta casi
    nunca está todavía en la app, y lo que bodega tiene en el papel es el folio. Así se cubren
    también los `SIN_GUIA`.
    - Confirmar deja el envío en `GUIA`, y la guía se trae, marca y asocia en el informe siguiente
      (A-06), como fijada a mano (`asociarDesdeInforme` recibe `garantizadoPorBodega`).
    - Un `DESCARTADO` se puede volver a confirmar si bodega se arrepiente.
  - **Criterios de aceptación**:
    - [x] Un repartidor recibe 403.
    - [x] Confirmar una propuesta la asocia como fijada a mano (`fijado_a_mano`), en el informe
      siguiente; confirmar dos veces da lo mismo.
    - [x] Descartar la saca de la lista y no vuelve en el informe siguiente.
  - **Cómo verificar**: `mvnw test -Dtest=RevisionEnviosServiceTest,EnvioExternoControllerTest`.

- [x] **A-08 Documentación del backend** · S · Depende de: A-04 a A-07 · Hecha el 2026-12-01.
  - **Resultado**:
    - En `CLAUDE.md`:
      - las variables nuevas;
      - un bloque "Asociar desde el informe de Samex" en la sección de Samex;
      - confirmar y descartar en "Bodega ve y corrige";
      - los endpoints nuevos, en la lista y en la tabla de roles;
      - la nota de `GUIAS_SYNC_TRANSPORTISTAS_EXTERNOS`, que ya no tiene que ir vacía.
    - En `env.ejemplo`, `GUIAS_SAMEX_IMPORTAR` y `GUIAS_SAMEX_AGENCIAS_ORIGEN`.
  - **Ajuste**: `SAMEX_DIAS_INFORME` es del lector, no del backend: se documenta con A-10, en el
    repo `samex`.
  - **Qué** (lo planificado):
    - En `CLAUDE.md`, la sección de Samex: el informe, la importación por folio, los controles,
      los envíos de varias guías y las variables `GUIAS_SAMEX_IMPORTAR`,
      `GUIAS_SAMEX_AGENCIAS_ORIGEN` y `SAMEX_DIAS_INFORME`.
    - `env.ejemplo` con las variables nuevas.
  - **Criterios de aceptación**:
    - [x] Cada variable y endpoint nuevos están en los dos archivos (grep): las dos variables, en
      `CLAUDE.md`, `env.ejemplo` y `application.properties`; los tres endpoints, en `CLAUDE.md`.

### Fase 2: el lector (repo `Guias/samex`)

- [x] **A-09 Bajar y leer el informe** · M · Depende de: A-01 · Hecha el 2026-12-01, en el repo
  `samex`, en su primer commit (`7f1e61b`, rama `main`, sin remoto).
  - **Resultado**:
    - `FilaInforme` (en `modelos.py`, el contrato con el backend), `lectores.leer_informe` y
      `Portal.informe`. La navegación por el menú se generalizó en `Portal._ir_a`.
    - Tests: 14 en `tests/test_informe.py` y 1 en `test_portal.py`. `pytest`: 52 tests y 0 fallas;
      `ruff` limpio, en el `.venv` que indica el README (estaba borrado: el Python del sistema no
      tiene `pydantic-settings` ni `ruff`).
    - **Probado contra el portal real**: una semana en 37 s, 18 envíos, 13 con entrega. Con el CSV
      de noviembre se leen los 108 envíos.
  - **Tropiezo**: Samex mostraba un aviso (una actualización programada) que tapaba "Informes
    Predefinidos", y el clic caía en el aviso. `Portal._apartar_avisos` lo esconde solo en la página
    del lector, sin cerrarlo en el portal, antes de cada navegación por el menú. Tiene su test, que
    falla sin la corrección; está documentado en `portal.md`.
  - **Decisiones**:
    - Una entrega sin hora queda sin fecha de entrega: no se cierra una guía con una hora que Samex
      no dio. En noviembre pasó en 1 de 101 entregadas.
    - El guion solo se parte entre números (`312075-312076`); un texto como `OC-175057` queda entero.
    - Una fecha ilegible viaja como `null` y el backend descarta esa fila con su motivo.
  - **No hecho**: que el backend anote cuántos documentos descartó (la otra mitad de R-07). Con el
    lector partiendo las celdas, en noviembre no se descarta ninguno: queda como mejora menor.
  - **Qué** (lo planificado):
    - `Portal.informe(desde, hasta)`, el recorrido del spike: los campos de fecha por JS, el
      diálogo del separador, la espera del enlace `fa-file-csv` (hasta 4 min) y la descarga.
    - `lectores.leer_informe(bytes)`: UTF-8 con BOM, `;`, columnas por nombre. Devuelve solo las
      de D-08: **descarta `DESTINATARIO`, `RECIBE` y `RUT_RECEPTOR`** sin guardarlas.
    - Los números de documento, separados por `|`; la fecha y la hora de entrega juntas, en hora de
      Chile.
    - **Revisión R-07**: hay celdas con números separados por guion (`312075-312076`, y algunas de
      más de 30 caracteres, todas de traslados en noviembre). El lector las parte por `[|,;/ -]`, y
      el backend anota cuántos documentos descartó, en vez de decir "no trae números de documento".
  - **Criterios de aceptación**:
    - [x] Fixture CSV escrito a mano (sin datos reales), con las 47 columnas y los casos de
      noviembre: dos folios, `OTROS DOCUMENTOS` con `|`, números con guion, sin entrega, el carácter
      mal codificado.
    - [x] Si falta una columna esperada → `PortalCambio`.
    - [x] Ningún campo personal llega al resultado (test).
  - **Cómo verificar**: `pytest -q` y `ruff check .`.

- [x] **A-10 La corrida nueva** · S · Depende de: A-04, A-09 · Hecha el 2026-12-02, en el repo
  `samex`, commit `1b805a1` (rama `main`).
  - **Resultado**:
    - `job.correr` baja el informe, lo manda (`BackendGuias.informe`, con `InformeProcesado` como
      respuesta) y busca por número solo las asociadas cuyo envío ya no viene en el informe, hasta
      `MAX_FOLIOS_POR_CORRIDA`. Un PDF que piden el backend y la búsqueda se sube una vez.
    - Variables nuevas del lector: `SAMEX_DIAS_INFORME` (21) y `GUIAS_TIMEOUT_INFORME` (300 s).
      `ErrorBackend` lleva el código HTTP, y así el job distingue el 409.
    - `pytest`: 54 tests y 0 fallas; `ruff` limpio.
    - **En seco contra el portal real** (2026-12-02): termina en 0. Tres semanas, 67 envíos: 59 de
      Santiago, 4 de Puerto Montt, 3 de Concepción y 1 de Antofagasta; 55 entregados; ninguno sin
      número de documento.
    - **Pregunta 8, respondida**: sí. En 8 envíos de Santiago, cada número de documento del informe
      está, exacto, entre las referencias del detalle, y la entrega coincide. La búsqueda por número
      no va a dejar en `CONFLICTO` lo que el informe asoció.
  - **Decisiones**:
    - **Se retiran `FOLIOS` y la búsqueda por folio**: ninguna guía se busca por su folio. La que no
      tiene envío la asocia el informe cuando Samex lo tenga. Un test lo fija: el portal simulado
      falla si se le busca por otra cosa que el número.
    - `MAX_FOLIOS_POR_CORRIDA` queda con su nombre, para no tocar el job desplegado, pero ahora es
      el tope de las búsquedas por número.
    - Sin `GUIAS_API_URL` y fuera de seco, la corrida termina en 1 antes de entrar al portal.
    - En seco solo se muestran conteos: ni números de envío ni comunas.
    - El tiempo cabe en los 900 s del job: hasta 240 s del informe, más 300 s del POST. Si ese POST
      vence, el reintento recibe 409 y la corrida termina en 0.
  - **Qué** (lo planificado): el job:
    1. baja el informe de los últimos `SAMEX_DIAS_INFORME` días;
    2. lo manda a `informe`;
    3. busca por número las `pendientes` que quedaron fuera de la ventana;
    4. baja y sube los PDF que pida el backend, como hoy.

    Se retira `buscar_guia` por folio. `DRY_RUN` muestra cuántos envíos y de qué clase, sin
    mandarlos. Es también la Samex T-22.
  - **De la revisión R-04**:
    - `informe` puede tardar más que los 60 s de `guias_timeout`, porque clasifica y asocia contra
      SAP. El POST lleva su propio timeout, de unos 5 minutos.
    - Un 409 de `informe` es "ya hay uno procesándose": la corrida termina en 0 con aviso, sin
      alerta.
  - **Criterios de aceptación**:
    - [x] Un 409 de `informe` termina la corrida en 0 (test).
    - [x] Tests con `httpx.MockTransport` para `informe`.
    - [x] Los tres caminos de salida siguen probados.
    - [x] Una corrida en seco contra el portal real termina en 0.
  - **Cómo verificar**: `pytest -q` y `python -m app.job` con `DRY_RUN=true`.

- [x] **A-10b El jefe marca SAMEX y el informe hace el resto** · S · Depende de: A-06, A-10 · Hecha
  el 2026-12-02, aprobada por el usuario ("Sí, los dos").
  - **Por qué**: el usuario fijó el flujo: cuando una GD de Samex aparece en el portal, el jefe le
    pone despachador SAMEX y listo. Al revisarlo aparecieron tres huecos:
    1. La sincronización saltaba las guías con pie SAMEX (`GUIAS_SYNC_TRANSPORTISTAS_EXTERNOS`
       valía `SAMEX` por defecto): el jefe no las veía.
    2. Con `GUIAS_SAMEX_IMPORTAR=false` el informe no asociaba nada, ni las guías que el jefe ya había
       marcado. Antes lo cubría la búsqueda por folio del lector, que A-10 retiró.
    3. Por lo mismo, una guía marcada cuyo envío no aparece no llegaba nunca a "Samex: revisar": esa
       marca nacía de las búsquedas por folio.
  - **Qué**:
    - `GUIAS_SYNC_TRANSPORTISTAS_EXTERNOS` queda vacía por defecto: las guías del pie SAMEX entran
      pendientes al portal.
    - `AsociacionEnviosService` asocia siempre. Con la importación apagada, solo los envíos cuyas GD
      ya marcó el jefe; los demás ni se buscan en SAP y siguen por asociar (no pasan a propuesta),
      así se asocian en el informe siguiente a que el jefe marque. `GUIAS_SAMEX_IMPORTAR` controla
      solo traer GD y marcar guías.
    - `EnviosExternosService.anotarSinEnvio`: en cada informe, la guía marcada que ningún envío
      asoció queda `NO_ENCONTRADO` con el porqué ("el envío N nombra el folio, pero quedó como
      propuesta…", o que el informe no trae su folio). A los 2 días hábiles, "Samex: revisar".
  - **Criterios de aceptación**:
    - [x] Con la importación apagada, la guía marcada se asocia y pide su PDF; una sin marcar no se
      toca ni pasa a propuesta, y se asocia cuando el jefe la marca; una GD fuera de la app no se
      trae ni se busca en SAP (tests).
    - [x] Un envío de dos guías con una sin marcar no asocia ninguna (A-06b).
    - [x] La marcada sin envío queda `NO_ENCONTRADO`, con el porqué, y se revisa a los 2 días
      hábiles; lo asociado y lo que quedó en conflicto no se tocan (tests).
    - [x] Si falla anotar las sin envío, lo asociado igual pide su PDF (R-04, test).
  - **Revisión** (`revision-exhaustiva`): aprobar con cambios; corregido lo siguiente, con test:
    - **R-01 (importante)**: con la importación apagada, un envío que bodega confirmó (A-07) quedaba
      retenido sin que nadie lo viera. Ahora se trae y se marca igual: confirmar es una decisión del
      jefe, como marcar la guía.
    - **R-02**: `anotarSinEnvio` escribe con un UPDATE condicionado
      (`EnvioExternoRepository.anotarSinEnvio`) y no pisa un "Fijar número" hecho entretanto.
    - **R-03**: si varios envíos nombran el folio, el motivo nombra primero al que lo tiene como GD,
      y entre ellos al que quedó más cerca de asociarse (un test por cada regla).
    - **R-04**: una GD de SAP que es otro documento con el folio marcado ya no se informa como "no
      está marcada".
    - **R-05**: lo que fijó bodega y la búsqueda por número no encontró no se toca (ni su motivo ni
      su última búsqueda, que ordena lo que el lector busca primero).
    - **R-06**: la tabla "Cómo encaja" ya no dice que la variable puede seguir en `SAMEX`.
    - **R-07**: tests del valor por defecto (`TransportistasExternosPorDefectoTest`) y del motivo
      cuando SAP no responde.
    - Sin cambio: la carrera de dos INSERT a la vez (bodega crea el seguimiento justo cuando corre el
      informe) hace fallar esa anotación, que se reintenta en el informe siguiente.
  - **Preguntas de la revisión, respondidas leyendo el `.env` de la VM (2026-12-02)**:

    | Variable | `/gd/` | `/gd-prueba/` |
    |---|---|---|
    | `GUIAS_SYNC_FILTRO_EXTRA` | `Series eq 11` | `Series eq 11` |
    | `GUIAS_SAP_UDF_ESTADO` | `true` | `true` |
    | `GUIAS_SYNC_TRANSPORTISTAS_EXTERNOS` | sin definir | vacía |
    | `GUIAS_SAMEX_MODO` | sin definir (`registrar`) | `cerrar` |
    | `GUIAS_SAMEX_IMPORTAR` | sin definir (`false`) | sin definir (`false`) |

    - **P-01: producción no sincroniza las series 71 y 72.** Con la importación apagada, esos envíos
      (~70 % en noviembre) no se asocian ni se ven: el jefe no tiene esas guías en el portal.
      **El usuario decidió importarlas** si salen desde Santiago (A-10c), con la importación
      encendida después de la sombra y de A-16.
    - **P-02**: en producción la variable no está definida, así que al desplegar esta rama las guías
      del pie SAMEX de la serie 11 entran al portal sin tocar el `.env`, y con `GUIAS_SAP_UDF_ESTADO`
      en `true` empieza a valer la marca desde SAP con `U_Despachador = SAMEX`. Producción está en
      `registrar` y el lector no tiene job contra `/gd/` (Samex T-23): nada se cierra solo. **Prueba
      está en `cerrar`**: si su job corre sin `DRY_RUN`, cierra las guías marcadas que el informe
      asocie (con los folios de TEST, en la práctica ninguna).
    - [x] Suite completa: 807 tests y 0 fallas. Se corrió en un worktree de la rama, porque otra
      sesión estaba editando la sincronización en la carpeta compartida.
  - **Al desplegar**: no hay que tocar el `.env` (ver P-02).

- [x] **A-10c La importación trae lo que el portal no tiene** · S · Depende de: A-10b · Hecha el
  2026-12-02, aprobada por el usuario ("Sí, así").
  - **Por qué**: el usuario decidió importar las GD de las series 71 y 72 que Samex despacha desde
    Santiago (pregunta 2). La importación además marcaba sola las guías de la serie 11 que el jefe ya
    ve en el portal, contra la regla de A-10b: lo que está en el portal lo marca el jefe.
  - **Qué**: con `GUIAS_SAMEX_IMPORTAR=true`, el informe trae y marca solo las GD que el portal no
    tiene; una guía del portal sin marcar espera al jefe, con la importación encendida o apagada. Lo
    que bodega confirmó en "Samex: revisar" se trae y se marca siempre (R-01 de A-10b). Que el envío
    salió desde Santiago ya lo controla `GUIAS_SAMEX_AGENCIAS_ORIGEN`.
  - **Criterios de aceptación**:
    - [x] Con la importación encendida, una guía del portal sin marcar no se marca, el envío sigue
      por asociar, y se asocia cuando el jefe la marca (test).
    - [x] Un envío con una guía del portal sin marcar no trae la otra (A-06b, test).
    - [x] La GD que el portal no tiene se sigue trayendo y marcando (los tests de A-06).

### Fase 3: frontend (repo `Frontend`)

- [x] **A-11 Samex: revisar, con envíos sin guía y propuestas** · M · Depende de: A-07 · Hecha el
  2026-12-02 en la rama `feat/samex-revisar` del Frontend (desde `feat/quitar-del-portal`).
  - **Resultado**: un bloque "Samex: envíos por revisar" junto a "Samex: revisar": número, fecha,
    comuna, documentos, el motivo y la GD que propone; "Confirmar" (la que proponía), "Confirmar con
    este folio" y "Descartar" (con confirmación). Cuántos traslados y de otra agencia se ignoraron.
    Lógica en `envios-externos.ts` (5 specs nuevos); 249 tests y el build. Sin probar en el navegador.
  - **Ajuste**: "Llegó por Samex (envío N)" quedó como "Llegó por el informe de Samex" (A-16c); el
    número del envío ya lo dice la columna de transporte.
  - **Hueco encontrado**: un envío `DESCARTADO` no aparece en la lista (el backend solo manda
    propuestas y sin guía), así que **el deshacer de A-16 no se puede hacer desde la pantalla**: la
    guía quitada tiene su envío descartado. **Cerrado el mismo día** (aprobado por el usuario): el
    `GET` suma `informe.descartados` (los de 60 días, los últimos primero) y la pantalla los muestra
    plegados en "Samex: envíos descartados", con "Confirmar". Backend 830 tests; Frontend 250 y el
    build.
  - **Qué** (lo planificado):
    - En el bloque "Samex: revisar", los envíos sin guía y las propuestas: número, fecha, comuna,
      números de documento, motivo, y "Confirmar con la guía…" o "Descartar".
    - Una guía que llegó por el informe dice "Llegó por Samex (envío N)".
    - La lógica pura va en `features/bodega/envios-externos.ts`.
  - **Criterios de aceptación**:
    - [x] `envios-externos.spec` cubre los textos de cada motivo y el orden (los más viejos
      primero).
    - [x] Confirmar recarga la tabla.
  - **Cómo verificar**: `pnpm test` y el build.

### Fase 4: pruebas por etapas y salida

- [ ] **A-12 Punta a punta en `/gd-prueba/`** · S · Depende de: A-06, A-10, A-11
  - **Qué**: TEST no tiene envíos reales con sus folios, así que `scripts/simular_informe.py` manda
    filas de informe inventadas que nombran folios de TEST (212, 228, 234), incluida una de la serie
    72 si existe en TEST, una con comuna distinta, una con dos folios y un traslado.
  - **Criterios de aceptación**:
    - [ ] Con `GUIAS_SAMEX_IMPORTAR=false`, solo se anota.
    - [ ] Con `true`, las guías entran marcadas y SAP TEST muestra `T`/SAMEX.
    - [ ] Con `simular_entrega.py` se cierran y llega `E`.
    - [ ] La de comuna distinta queda propuesta; el traslado, ignorado.
- [ ] **A-13 Sombra en producción** · S · Depende de: A-12 y Samex T-16 · Reemplaza a Samex T-23
  - **Qué**:
    1. Desplegar.
    2. Configurar `GUIAS_SAMEX_IMPORTAR=false` y `GUIAS_SAMEX_MODO=registrar`, con el job sin
       `DRY_RUN`.
    3. Durante 1 semana, revisar lo anotado.
    4. Después, con A-16 desplegada, `GUIAS_SAMEX_IMPORTAR=true` otra semana, todavía en
       `registrar`.
  - **Criterios de aceptación**:
    - [ ] Al menos el 90 % de los envíos a clientes desde Santiago en `GUIA`
      (`select decision, count(*) from envio_portal group by 1`).
    - [ ] 0 errores en una muestra de 10 PDF revisados contra su guía.
    - [ ] Las guías importadas muestran `T`/SAMEX en SAP productivo.
- [ ] **A-14 Encender el cierre** · S · Depende de: A-13
  - **Qué**: Samex T-24 (`GUIAS_SAMEX_MODO=cerrar`) y, si se decide (pregunta 5), Samex T-25 para
    los envíos anteriores.
  - **Rollback**: volver a `registrar` o a `GUIAS_SAMEX_IMPORTAR=false`. "Quitar número" deshace
    una asociación mientras la guía siga pendiente.
  - **Criterios de aceptación**:
    - [ ] Las primeras 10 guías cerradas tienen el PDF correcto, la hora de Samex y `E` en SAP.

- [ ] **A-16 Quitar del portal una guía que trajo el informe** · M · Depende de: A-10c · Va antes de
  encender `GUIAS_SAMEX_IMPORTAR` en producción (A-13, paso 4). Diseño del 2026-12-02, **por
  aprobar**: toca migración, contrato con el frontend y lo que se manda a SAP.
  - **Por qué**: el usuario aceptó importar las GD de las series 71 y 72 que salen desde Santiago,
    con la condición de poder sacar del portal las que no le corresponden a esta bodega. Hoy una guía
    no se borra ni se oculta.
  - **Criterio de éxito**: el jefe saca del portal, con un botón, una guía que el informe trajo por
    error; no vuelve con el informe siguiente, y SAP queda como antes de importarla (`P`, sin
    despachador).
  - **Decisiones**:
    - **D-16a Se oculta, no se borra.** Opciones: borrar la fila, u ocultarla con una marca. Se oculta
      (`quitada_en`): el aviso a SAP lo reintenta el `@Scheduled` a partir de la fila, y sin ella la
      `P` no llegaría si SAP está caído. Además la importación es idempotente por `DocEntry`: con la
      fila presente, un envío nuevo que la nombre la encuentra y no la vuelve a traer (D-16d).
    - **D-16b Solo las que trajo el informe** (`traida_por_informe`, que se marca al importarla en
      `AsociacionEnviosService`). Opciones: cualquier guía pendiente, o una columna `origen` con
      todos los orígenes. Se elige la marca simple: es lo que pidió el usuario, y quitar una de la
      sincronización no sirve de nada, porque la sincronización la trae de nuevo.
    - **D-16c SAP, por el camino de siempre.** Quitar primero la desmarca como "Despacho externo:
      ninguno" (`definirTransportista(id, null)`): `P` sin `U_Despachador`, `sincronizada = false`
      y el reintento de siempre. Queda `P` y no vacío, como estaba: la importación solo trae GD con
      `U_EstadoLog` vacío o `P` (`motivoParaNoTraer`), y la app no escribe vacío.
    - **D-16d El informe no la vuelve a tocar.**
      - Su seguimiento (`envio_externo`) se borra, y su envío pasa a `DESCARTADO`, con el motivo
        "bodega quitó del portal la guía folio F". Un envío de varias guías también: las otras siguen
        asociadas y se refrescan, porque el refresco y el PDF no miran la decisión del envío.
      - Un envío nuevo que la nombre la encuentra en la app, quitada: `motivoParaNoTocar` dice
        "bodega la quitó del portal" y el envío va a propuesta.
      - **Deshacer**: si bodega confirma ese envío en "Samex: revisar" (A-07), la guía vuelve al
        portal, marcada y asociada. Así no hace falta otro botón.
    - **D-16e Fuera de las listas, no de la base.** `GET /api/guias` no las trae, ni al jefe ni al
      repartidor; `GET /api/guias/{id}` sí, con `quitadaEn`, para poder explicar qué pasó. Asignarle
      repartidor o transportista, y entregarla o rechazarla, es 409: se revisa en
      `GuiaService.obtenerPendiente` y `validarQuePuedaResolverse`, por donde pasan todos esos.
      Horario y dirección no se bloquean: no cambian nada fuera de la app.
  - **Contrato nuevo**:
    - `POST /api/guias/{id}/quitar`, sin cuerpo, solo `JEFE_BODEGA`. Responde la guía. 409 si no la
      trajo el informe, no está pendiente o tiene repartidor; quitar una ya quitada no hace nada y
      responde 200. Repartidor: 403.
    - `Guia` suma `traidaPorInforme` (boolean) y `quitadaEn` (instante o null). Ningún campo cambia
      de nombre.
  - **Tareas**:
    - [x] **A-16a La marca y la migración** · S · Hecha el 2026-12-02, después de juntar
      `fix/sync-guias-cerradas` en esta rama (merge `09d6a39`, sin conflictos, 816 tests).
      - V21: `guia.traida_por_informe boolean not null default false` y `guia.quitada_en timestamptz`.
        Ninguna guía actual la trajo el informe: la importación nunca estuvo encendida.
      - `AsociacionEnviosService` marca la guía que trae (también la que confirmó bodega), con
        `GuiaService.marcarTraidaPorInforme`.
      - Criterios:
        - [x] La importada queda marcada, también la que confirmó bodega; la que ya estaba en el
          portal no (tests en `AsociacionEnviosServiceTest`, que fallaban antes del cambio).
        - [x] La app arranca con `ddl-auto=validate` (los tests con contexto de Spring).
      - `quitada_en` todavía no la usa nadie: es de A-16b.
    - [x] **A-16b Quitar** · M · Depende de: A-16a · Hecha el 2026-12-02: 11 tests nuevos (8 de
      servicio, 3 del controller); cuatro mutaciones (listas, propuesta, deshacer, 409) hacen fallar
      cada una su test. El endpoint vive en `EnvioExternoController`, junto a `envio-externo`.
      - `GuiaService.quitarDelPortal`, el endpoint, las listas sin quitadas, el 409 en
        `obtenerPendiente`, el envío descartado y el seguimiento borrado; D-16d en
        `AsociacionEnviosService`.
      - Criterios (tests):
        - [x] Una quitada no aparece en `GET /api/guias` con ningún filtro y sí por id.
        - [x] SAP recibe `P` sin `U_Despachador` (`EstadoLogistico.cuerpoPatch`).
        - [x] El informe siguiente no la trae ni la marca; un envío nuevo que la nombra va a
          propuesta; confirmado por bodega, vuelve al portal asociada.
        - [x] En un envío de dos guías, quitar una deja la otra asociada y su PDF la cierra.
        - [x] 409: no la trajo el informe, resuelta, con repartidor, y cualquier cambio sobre una
          quitada. 403 al repartidor (`@PreAuthorize`).
      - Documentar en `CLAUDE.md`: el endpoint, la tabla de roles y el comportamiento.
    - [x] **A-16c El botón** (repo `Frontend`) · S · Depende de: A-16b · Hecha el 2026-12-02 en la rama
      `feat/quitar-del-portal` del Frontend (desde `feat/entrega-sin-foto`, sin commit): 244 tests y el
      build, sin probar en el navegador (las guías de ejemplo no traen una del informe).
      - `Guia` en `core/models/guia.model.ts`, la llamada en `core/services/guias.service.ts` y, en la
        tabla de bodega (`features/bodega/bodega.component.ts`), "Quitar del portal" con confirmación
        solo en las pendientes que trajo el informe, que además dicen "Llegó por el informe de Samex".
      - Criterios: spec de cuándo se muestra el botón; quitar recarga la tabla; `pnpm test` y el build.
  - **Preguntas, con su respuesta por defecto**:
    1. ¿Solo las que trajo el informe? *Por defecto: sí (D-16b).*
    2. ¿Hace falta un botón para deshacer? *Por defecto: no; se confirma el envío en "Samex: revisar".*
    3. ¿Se pide un motivo al quitar? *Por defecto: no; el envío descartado dice qué guía se quitó.*
    4. ¿Las quitadas se ven en algún lado? *Por defecto: no en las listas; sí por id.*
  - **Antes de A-16a**: juntar esta rama con `fix/sync-guias-cerradas`, que trae V20, para que V21
    quede encima de las dos (ver el riesgo de las migraciones).

### Fase 5: opcional

- [ ] **A-15 Asociador por puntaje para los envíos sin folio** · M · Entra solo si en la sombra
  más del 10 % de los envíos a clientes quedan sin guía.
  - **Qué**: el diseño de la primera versión de este plan: monto, teléfono, comuna y nombre, leídos
    del detalle del envío, con propuestas para bodega y sin aplicarse solo.

## Registro de cambios del plan

- 2026-11-30: borrador, pedido por la sesión de Samex porque el folio de la GD no aparecía en los
  envíos reales. Recomendaba un asociador por reglas con puntaje y Gemini solo como desempate.
- 2026-12-01: plan aprobado; fase 0 hecha el mismo día.
  - **Hallazgos**:
    - El informe de Samex trae el folio de la GD en el 97 % de los envíos a clientes desde
      Santiago.
    - Esas GD no estaban en la app: 70 % de las series 71 y 72, casi todas cerradas.
    - Las guías de TEST no pueden coincidir nunca con envíos reales.
  - **Decisión** (puerta G-0): no se construye el asociador con puntaje ni se usa IA.
    - El lector baja el informe.
    - El backend trae la GD por folio, de cualquier serie, la marca SAMEX y la asocia con
      controles de fecha, comuna y origen.
    - Un envío puede ser de varias guías.
  - **Las tareas de las fases 1 a 5 se reescribieron**; falta aprobarlas, y quedan 5 preguntas
    abiertas.
- 2026-12-01: el usuario aprueba el diseño nuevo. A-04 hecha (ver la tarea): `resultado` y `motivo`
  pasan a la migración de A-05 (V17), y `asociado_por` a la de A-06 (V18).
- 2026-12-01: A-05 hecha. La columna de la decisión se llama `decision` y no `resultado`. Un folio
  repetido pasa a propuesta también el envío anterior, y A-06 tiene que respetar una asociación que
  ya exista.
- 2026-12-01: A-06 dividida (el envío con varias guías pasa a A-06b) y hecha. Se descarta
  `asociado_por`: el folio está entre las referencias del envío y lo confirmado por bodega ya queda en
  `fijado_a_mano`.
- 2026-12-01: **revisión de A-04 a A-06** (`revision-exhaustiva`): cambios requeridos. Se corrigieron
  R-01 a R-06 y se sumaron los tests de R-08 (suite completa: 764 tests y 0 fallas):
  - **R-02, la regla de oro**: la evidencia es de un número de envío. Si el número de un seguimiento
    cambia, `EnvioExterno.setNumero` descarta su PDF, su hash, su fecha de entrega y `fijado_a_mano`.
    Antes, una guía podía cerrarse con el PDF de otro envío. Además, el informe no pisa un número que
    fijó bodega (409).
  - **R-01**: si bodega quita o cambia el número que puso el informe, ese envío pasa a `PROPUESTA`
    y no se vuelve a asociar solo ni a marcar la guía.
  - **R-03**: solo se buscan folios que caben en 32 bits (en noviembre había 15 números más grandes).
    Si SAP rechaza un lote con un 4xx, se reintenta envío por envío y solo queda pendiente el malo;
    si SAP no responde, no se insiste.
  - **R-04**: `ProcesoInformeService` procesa un informe a la vez (el segundo recibe 409), y en la
    asociación un envío que falla no corta la corrida. Lo del lector pasa a A-10.
  - **R-05**: si el envío ya es de otra guía, no se trae la GD.
  - **R-06**: solo se refrescan los envíos que vinieron en el informe de esta corrida.
  - **Prueba de mutación**: con cada corrección desactivada fallan los 7 tests que la cuidan.
  - **Pendiente**:
    - R-07 pasa a A-09.
    - R-09 queda en este plan (criterios marcados, nombres de tests) y en A-08.
    - Las preguntas 6 a 8 son nuevas.
    - Los tests de servicio siguen siendo transaccionales de punta a punta: no ejercitan los límites
      de transacción reales (R-08).
- 2026-12-01: A-04 a A-06 commiteados en `feat/asociacion-envios-samex` (0c8f475), sobre el arreglo
  `fix/sync-guias-cerradas`. A-06b hecha:
  - un envío se comparte solo si sus referencias nombran a todas sus guías dueñas;
  - se asocia entero o va entero a propuesta;
  - un mismo PDF para todas sus guías;
  - pregunta 7 con su respuesta por defecto.

  Se reescribió un test de la regla vieja (ver A-06b). Suite completa: 772 tests y 0 fallas.
- 2026-12-01: A-06b commiteada (0bfb86e). A-07 hecha, con el contrato que aprobó el usuario:
  - confirmar recibe un folio y no un `guiaId`;
  - estado nuevo `DESCARTADO`;
  - V19 `confirmado_por_bodega`: lo confirmado se asocia como fijado a mano.

  Suite completa: 789 tests y 0 fallas.
- 2026-12-01: A-07 commiteada (93a828d). A-08 hecha: `CLAUDE.md` y `env.ejemplo` al día. El backend
  del plan está completo; sigue el lector (A-09, A-10) y la pantalla (A-11).
- 2026-12-01: A-08 commiteada (0794b4f). A-09 hecha en el repo `samex`, sin commit:
  - el lector baja y lee el "Reporte envios completo", probado contra el portal real;
  - un aviso de Samex tapaba el menú: ahora se esconde en la página del lector.
- 2026-12-01: primer commit del repo `samex` (`7f1e61b`, `main`, sin remoto): el lector entero (lo del
  23-11 y A-09), los spikes sin `spike/salida` y 52 tests. Revisado antes de commitear: sin secretos ni
  datos de clientes.
- 2026-12-02: A-10 hecha y commiteada en el repo `samex` (`1b805a1`, `main`):
  - la corrida parte del informe y ya no busca guías por folio (se retira `FOLIOS`);
  - en seco contra el portal real termina en 0, con 67 envíos en tres semanas;
  - pregunta 8 respondida: el detalle del envío trae los números de documento del informe entre sus
    referencias (8 de 8).
- 2026-12-02: el usuario fijó el flujo: el jefe marca SAMEX en el portal y el informe hace el resto.
  A-10b cierra los tres huecos que tenía:
  - las guías del pie SAMEX no entraban al portal;
  - con la importación apagada el informe no asociaba nada;
  - la guía marcada sin envío no llegaba a "Samex: revisar".

  A-11 se revisa con este flujo: la pantalla de propuestas sirve sobre todo si se enciende la
  importación.
- 2026-12-02: A-10b commiteada (`b3a9602`). Leído el `.env` de la VM: producción solo sincroniza la
  serie 11. El usuario decidió importar las GD de las series 71 y 72 que salen desde Santiago, y
  poder sacar del portal las que no correspondan:
  - A-10c hecha: la importación trae solo lo que el portal no tiene; lo del portal lo marca el jefe;
  - A-16 nueva, "Quitar del portal", antes de encender la importación.
- 2026-12-02: A-10c commiteada (`6a2c13c`). Diseño de A-16 ("Quitar del portal"), por aprobar: se oculta
  y no se borra, solo las que trajo el informe, SAP vuelve a `P` por el camino de siempre, el envío
  queda descartado y confirmarlo en "Samex: revisar" la devuelve. Riesgo nuevo: las migraciones de
  esta rama (V16 a V19) y la V20 de `fix/sync-guias-cerradas` tienen que desplegarse juntas.
- 2026-12-02: el usuario rechazó "Samex: envíos por revisar" y "Samex: envíos descartados" (A-11): el
  envío sin datos no sale, las tablas ya son editables y el PDF de Samex trae el número de la GD. No se
  despliegan: producción va sin ellas. El flujo que definió: **el jefe mira el destino y, por la
  distancia, marca la guía SAMEX** (`U_Despachador = SAMEX`, `U_EstadoLog = T`); la guía no lo dice en
  ninguna parte.
- 2026-12-02: **en producción** (A-13 empezada, en sombra):
  - `max` avanzado a esta rama (backend `edfff61`) y a `feat/quitar-del-portal` (Frontend `44489f1`).
  - Respaldo previo en la VM: `/var/lib/guias/respaldos/guias-antes-de-v21-20261202.sql.gz`.
  - Desplegado `/gd/`: V16 a V21 aplicadas, servicio activo, sin errores.
  - `.env`: `GUIAS_INTEGRACIONES_AUDIENCIA` y `GUIAS_INTEGRACIONES_CUENTAS` (samex-runner); nginx: la
    ruta `/gd/api/integraciones` con 16 MB. Copias de los dos antes del cambio.
  - El job `samex-sync` se reusó para producción (sin nuevos permisos del Owner): `/gd-prueba` quedó sin
    lector. Scheduler activo, cada hora de 8 a 20, lunes a viernes.
  - La primera corrida falló por una ventana nueva del portal de Samex (pide un correo); arreglado en
    el lector (`8769ea4` en `samex`). La corrida siguiente: 70 envíos, 45 con GD, 0 asociadas (nadie
    había marcado SAMEX todavía).
  - Sigue `GUIAS_SAMEX_MODO=registrar`. Falta revisar lo asociado y encender el cierre (A-14).
