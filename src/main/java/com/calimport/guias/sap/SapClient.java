package com.calimport.guias.sap;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Lo que Guías necesita de SAP: el repartidor que inicia sesión, las guías por despachar, su
 * estado de última milla y el correo del cliente para el aviso de entrega.
 */
@Component
public class SapClient {

    private static final Logger log = LoggerFactory.getLogger(SapClient.class);

    private final SapSessionManager sessionManager;

    public SapClient(SapSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    /**
     * Guías de despacho emitidas en un rango de fechas, con solo los campos que la app
     * necesita.
     *
     * @param hasta última fecha incluida; {@code null} trae todo desde {@code desde} en
     *     adelante. Acotar por arriba sirve para reimportar un día puntual sin arrastrar
     *     todo lo emitido después.
     *
     * <p>El {@code $select} importa: sin él, SAP devuelve el documento completo con todas
     * sus líneas (cientos de campos por guía). Acotarlo baja la respuesta a una fracción.
     *
     * <p>Lee todas las páginas y las devuelve en un solo {@code value}, en el orden de SAP.
     * Service Layer entrega 20 por página si no se le pide otra cosa, y antes se leía solo la
     * primera: en un día con más guías pendientes, el resto no llegaba nunca. Si la primera
     * respuesta no trae {@code value} se devuelve como llegó, y la sincronización lo informa;
     * si falta en una página siguiente, lanza, porque tomarla como "no hay más" dejaría guías
     * fuera sin aviso.
     *
     * @param filtroExtra condición OData opcional que se suma a la fecha, para separar las
     *     guías que despacha Calimport de las que retira el cliente. Sale de configuración
     *     y no de la request: todavía no está confirmado cuál es el criterio correcto en
     *     esta instalación, así que se deja ajustable sin recompilar.
     */
    public JsonNode fetchGuiasDeDespacho(LocalDate desde, LocalDate hasta, String filtroExtra,
                                         boolean conEstadoLogistico) {
        // Se arma de una sola vez: la lambda de abajo solo puede capturar variables que no
        // se reasignan ("effectively final"), asi que un filter += aca no compila.
        //
        // No se exige que la guia siga abierta (DocumentStatus): "guia y factura" la cierra al
        // facturarla, antes de que salga el camion, y con esa condicion esas guias no llegaban
        // nunca al portal. Que guia cerrada se despacha lo decide GuiaSyncService con el pie.
        // Las anuladas si quedan fuera, con Cancelled eq 'tNO': es el filtro que ya usa el
        // informe del Panel de Facturadores sobre las mismas DeliveryNotes. El documento de
        // anulacion que SAP crea al anular se reconoce por CancelStatus, en GuiaSyncService.
        //
        // El estado logistico se pide solo si el UDF existe en esta instalacion. Pedirlo
        // cuando no existe no devuelve vacio: SAP responde 400 "Property 'U_EstadoLog' of
        // 'Document' is invalid" y la sincronizacion completa se cae. Comprobado contra el
        // Service Layer real (existe en CALIMPORT_TEST, no en CALIMPORT_PRODUCTIVO).
        //
        // Se acepta null ademas de 'P' porque en la practica los documentos llegan con el
        // campo vacio: el valor por defecto del UDF no esta aplicado, y de todas formas los
        // documentos anteriores a que se creara el campo nunca lo van a tener. Una guia que
        // esta app nunca toco esta pendiente, se llame null o 'P'. Sin esto la
        // sincronizacion trae cero guias, que es lo que paso al probarlo.
        // "hasta" es opcional y va incluido: DocDate no lleva hora (SAP la guarda siempre a
        // medianoche), asi que "le 2026-09-23" trae todas las guias de ese dia.
        String base = "DocDate ge '" + desde + "' and Cancelled eq 'tNO'";
        String porRango = hasta == null ? base : base + " and DocDate le '" + hasta + "'";
        String porFecha = conEstadoLogistico
                ? porRango + " and (U_EstadoLog eq 'P' or U_EstadoLog eq null)"
                : porRango;
        String filter = (filtroExtra == null || filtroExtra.isBlank())
                ? porFecha
                : porFecha + " and (" + filtroExtra + ")";
        String campos = camposDeGuia(conEstadoLogistico);

        ObjectNode todas = JsonNodeFactory.instance.objectNode();
        ArrayNode filas = todas.putArray("value");
        Integer ultimoDocEntry = null;
        for (int pagina = 0; pagina < MAX_PAGINAS_GUIAS; pagina++) {
            // Cada pagina sigue desde el ultimo DocEntry de la anterior, y no con $skip: el
            // filtro depende de U_EstadoLog, y si mientras se pagina una guia ya leida pasa a T
            // (la retira un repartidor), el conjunto se achica y $skip se saltaria una fila.
            String filtroPagina = ultimoDocEntry == null ? filter : filter + " and DocEntry gt " + ultimoDocEntry;
            String uri = "/DeliveryNotes?$filter={filter}&$select=" + campos + "&$orderby=DocEntry";
            JsonNode respuesta = sessionManager.executeWithSession(cookie ->
                    sessionManager.getRestClient().get()
                            // ClosingRemarks es el pie del documento (T0.[Footer] en una consulta):
                            // ahi viene escrita la direccion de despacho real y el horario de
                            // recepcion. Es campo estandar de SAP, no un UDF, asi que pedirlo no
                            // corre el riesgo del 400 que tienen los U_*.
                            .uri(uri, filtroPagina)
                            .header("Cookie", cookie)
                            .header("Prefer", "odata.maxpagesize=" + GUIAS_POR_PAGINA)
                            .retrieve()
                            .body(JsonNode.class));
            JsonNode value = respuesta == null ? null : respuesta.get("value");
            if (value == null || !value.isArray()) {
                if (pagina == 0) {
                    return respuesta;
                }
                throw new IllegalStateException("SAP no devolvio un arreglo 'value' en la pagina "
                        + (pagina + 1) + " de las guias");
            }
            value.forEach(filas::add);
            if (!hayOtraPagina(respuesta) || value.isEmpty()) {
                return todas;
            }
            ultimoDocEntry = mayorDocEntry(value);
            if (ultimoDocEntry == null) {
                throw new IllegalStateException("SAP devolvio una pagina de guias sin DocEntry: "
                        + "no hay desde donde pedir la siguiente");
            }
        }
        throw new IllegalStateException("SAP siguio paginando las guias despues de "
                + MAX_PAGINAS_GUIAS + " paginas");
    }

    /**
     * Los campos de una guía que lee la sincronización.
     *
     * <p>U_Despachador es un UDF, como U_EstadoLog: se pide solo si existen en esta instalacion. Es
     * donde bodega deja "SAMEX" al crear la guia en SAP. DocumentStatus y CancelStatus son estandar
     * y los usa GuiaSyncService: una guia cerrada entra solo si el pie dice despacho, y el documento
     * de anulacion no entra.
     */
    private static String camposDeGuia(boolean conEstadoLogistico) {
        return "DocEntry,FolioNumber,DocDate,CardName,Address,Address2,Comments,ClosingRemarks"
                + ",DocumentStatus,CancelStatus"
                + (conEstadoLogistico ? ",U_Despachador" : "");
    }

    /** Folios por consulta: un $filter con cientos de "or" es una URL que el servidor puede rechazar. */
    private static final int FOLIOS_POR_CONSULTA = 15;

    /**
     * Las guías de despacho con esos folios ({@code FolioNumber}), no anuladas, de cualquier serie y
     * estén abiertas o cerradas. Son las GD que nombra un envío de un transportista externo (plan
     * {@code asociacion-envios-samex}): que el transportista tenga el envío prueba que la guía salió,
     * así que no se le aplican los filtros de la sincronización.
     *
     * <p>Trae los mismos campos que la sincronización, para poder importarlas igual, y con los UDF
     * encendidos también {@code U_EstadoLog}: una guía que ya tomó otro no se pisa. El documento de
     * anulación que SAP crea al anular trae {@code Cancelled = tNO}; lo descarta quien llama, por
     * {@code CancelStatus}, igual que la sincronización.
     *
     * <p>Los folios son números: no entra texto del portal en la consulta.
     *
     * @return las filas, sin repetir el arreglo {@code value}; vacía si no hay folios.
     * @throws IllegalStateException si una respuesta no trae {@code value} o trae otra página: tomarla
     *     como "ninguna GD" dejaría el envío sin guía sin que nadie se entere.
     */
    public List<JsonNode> fetchGuiasPorFolio(Collection<Long> folios, boolean conEstadoLogistico) {
        List<Long> lista = folios == null ? List.of() : List.copyOf(folios);
        String campos = camposDeGuia(conEstadoLogistico) + (conEstadoLogistico ? ",U_EstadoLog" : "");
        List<JsonNode> guias = new ArrayList<>();
        for (int desde = 0; desde < lista.size(); desde += FOLIOS_POR_CONSULTA) {
            List<Long> lote = lista.subList(desde, Math.min(desde + FOLIOS_POR_CONSULTA, lista.size()));
            String filtro = "Cancelled eq 'tNO' and ("
                    + String.join(" or ", lote.stream().map(folio -> "FolioNumber eq " + folio).toList()) + ")";
            JsonNode respuesta = sessionManager.executeWithSession(cookie ->
                    sessionManager.getRestClient().get()
                            .uri("/DeliveryNotes?$filter={filter}&$select=" + campos + "&$orderby=DocEntry", filtro)
                            .header("Cookie", cookie)
                            .header("Prefer", "odata.maxpagesize=" + GUIAS_POR_PAGINA)
                            .retrieve()
                            .body(JsonNode.class));
            JsonNode value = respuesta == null ? null : respuesta.get("value");
            if (value == null || !value.isArray()) {
                throw new IllegalStateException("SAP no devolvio un arreglo 'value' al buscar guias por folio");
            }
            if (hayOtraPagina(respuesta)) {
                throw new IllegalStateException("SAP devolvio mas de " + GUIAS_POR_PAGINA + " guias para "
                        + lote.size() + " folios");
            }
            value.forEach(guias::add);
        }
        return guias;
    }

    /** Guías por página. Con el {@code $select} acotado, cien filas son una respuesta liviana. */
    private static final int GUIAS_POR_PAGINA = 100;
    /** Tope de páginas de guías: si SAP repitiera el nextLink, el ciclo no termina nunca. */
    private static final int MAX_PAGINAS_GUIAS = 50;

    /** El mayor DocEntry de una página, o null si ninguna fila lo trae. */
    private static Integer mayorDocEntry(JsonNode filas) {
        Integer mayor = null;
        for (JsonNode fila : filas) {
            if (fila.hasNonNull("DocEntry")) {
                int docEntry = fila.get("DocEntry").asInt();
                mayor = mayor == null ? docEntry : Math.max(mayor, docEntry);
            }
        }
        return mayor;
    }

    /** Service Layer avisa que hay más con {@code odata.nextLink} ({@code @odata.nextLink} en v2). */
    private static boolean hayOtraPagina(JsonNode respuesta) {
        return respuesta.hasNonNull("odata.nextLink") || respuesta.hasNonNull("@odata.nextLink");
    }

    /**
     * Guías de despacho tal como las devuelve SAP, sin filtrar ni recortar campos.
     *
     * <p>A propósito no lleva {@code $select}: la idea es ver el documento completo para
     * confirmar cómo se llaman realmente los campos en esta instalación (de dónde sale el
     * folio, con qué se filtran las guías por despachar) antes de fijar el mapeo. Cuando
     * eso esté decidido, este método se reemplaza por uno que traiga solo lo necesario.
     *
     * <p>Se ordena por DocEntry descendente para que las primeras filas sean las guías
     * más recientes, que son las útiles para revisar.
     */
    public JsonNode fetchDeliveryNotes(int top) {
        return sessionManager.executeWithSession(cookie ->
                sessionManager.getRestClient().get()
                        .uri("/DeliveryNotes?$top={top}&$orderby=DocEntry desc", String.valueOf(top))
                        .header("Cookie", cookie)
                        .retrieve()
                        .body(JsonNode.class));
    }

    /**
     * Escribe el estado logístico de una guía en SAP, que es la fuente de verdad: Postgres
     * solo amortigua la mala señal mientras el dato llega hasta acá.
     *
     * <p>Va por PATCH y no por PUT: PUT reemplazaría el documento completo y borraría todo
     * lo que no venga en el cuerpo. Acá se tocan únicamente los UDF del ciclo de última
     * milla, y el resto de la guía queda intacto.
     *
     * <p>Un valor {@code null} en el mapa se envía como null de JSON y limpia el campo en
     * SAP: es lo que necesita el reset del jefe de bodega, que devuelve una guía rechazada
     * a pendiente dejando despachador y motivo en blanco. Por eso el mapa se arma con
     * {@link java.util.HashMap} y no con {@code Map.of}, que no admite nulls.
     *
     * <p>Service Layer responde 204 sin cuerpo, así que no hay nada que deserializar.
     *
     * <p>Ante un 400 se reintenta <b>una vez con una sesión nueva</b>. Una sesión puede
     * quedar inservible para escribir sin que SAP responda 401: el 28-09-2026, después de
     * que cambiaron la definición de los UDF en TEST, la sesión abierta de la app recibía
     * "Could not commit transaction: Error -1" (-1116) en cada PATCH, mientras el mismo
     * cuerpo exacto pasaba con cualquier sesión nueva. Como solo se renovaba ante 401, la
     * guía quedó trabada hasta reiniciar la app. El PATCH manda el estado completo, así que
     * repetirlo es inofensivo; si con sesión nueva también falla, el error es de los datos
     * y se propaga para que quede para el reintento.
     */
    public void actualizarEstadoLogistico(int docEntry, Map<String, Object> campos) {
        try {
            sessionManager.executeWithSession(cookie -> patchEstado(docEntry, campos, cookie));
        } catch (HttpClientErrorException.BadRequest e) {
            log.warn("SAP rechazo el estado de DocEntry {} (400); se reintenta una vez con sesion nueva", docEntry);
            sessionManager.descartarSesion();
            sessionManager.executeWithSession(cookie -> patchEstado(docEntry, campos, cookie));
        }
    }

    private Void patchEstado(int docEntry, Map<String, Object> campos, String cookie) {
        sessionManager.getRestClient()
                .patch()
                .uri("/DeliveryNotes({docEntry})", docEntry)
                .header("Cookie", cookie)
                .contentType(MediaType.APPLICATION_JSON)
                .body(campos)
                .retrieve()
                .toBodilessEntity();
        return null;
    }

    /**
     * El cliente ({@code CardCode}) de una guía, para el correo de despacho. Se pide al
     * enviar y no se guarda en la sincronización: así sirve también para las guías que ya
     * estaban importadas cuando nació el correo.
     *
     * <p>Con {@code $filter} y no {@code DeliveryNotes(docEntry)}: una guía que no está en
     * SAP (las creadas a mano en la app) da un arreglo vacío en vez de un 404.
     */
    public JsonNode fetchClienteDeGuia(int docEntry) {
        String filter = "DocEntry eq " + docEntry;
        return sessionManager.executeWithSession(cookie ->
                sessionManager.getRestClient().get()
                        .uri("/DeliveryNotes?$filter={filter}&$select=DocEntry,CardCode", filter)
                        .header("Cookie", cookie)
                        .retrieve()
                        .body(JsonNode.class));
    }

    /**
     * El correo de la ficha del cliente ({@code EmailAddress}), el mismo que usa la app de
     * HES para pedirle la HES. Puede traer varios separados por {@code ;} o coma.
     */
    public JsonNode fetchCorreoDelCliente(String cardCode) {
        String filter = "CardCode eq '" + (cardCode == null ? "" : cardCode.replace("'", "''")) + "'";
        return sessionManager.executeWithSession(cookie ->
                sessionManager.getRestClient().get()
                        .uri("/BusinessPartners?$filter={filter}&$select=CardCode,EmailAddress", filter)
                        .header("Cookie", cookie)
                        .retrieve()
                        .body(JsonNode.class));
    }

    /** Tope de páginas al leer los empleados: si SAP repitiera el nextLink, el ciclo no termina nunca. */
    private static final int MAX_PAGINAS_EMPLEADOS = 50;
    private static final int EMPLEADOS_POR_PAGINA = 200;

    /**
     * Todos los empleados de SAP, activos e inactivos, para poner al día la lista de
     * repartidores: los inactivos hacen falta para dar de baja a quien dejó la empresa.
     *
     * <p>Service Layer pagina (20 por página si no se pide otra cosa) y avisa que hay más con
     * {@code odata.nextLink} ({@code @odata.nextLink} en v2). Se sigue con {@code $skip} propio en
     * vez de usar la URL del nextLink, que viene ya codificada y se volvería a codificar.
     *
     * @throws IllegalStateException si una página no trae {@code value}: tomarla como "sin
     *     empleados" terminaría dando de baja a todos los repartidores.
     */
    public List<EmpleadoSap> fetchEmpleados() {
        List<EmpleadoSap> empleados = new ArrayList<>();
        int saltar = 0;
        for (int pagina = 0; pagina < MAX_PAGINAS_EMPLEADOS; pagina++) {
            String uri = "/EmployeesInfo?$select=" + EmpleadoSap.CAMPOS + "&$orderby=EmployeeID&$skip=" + saltar;
            JsonNode respuesta = sessionManager.executeWithSession(cookie ->
                    sessionManager.getRestClient().get()
                            .uri(uri)
                            .header("Cookie", cookie)
                            .header("Prefer", "odata.maxpagesize=" + EMPLEADOS_POR_PAGINA)
                            .retrieve()
                            .body(JsonNode.class));
            JsonNode value = respuesta == null ? null : respuesta.get("value");
            if (value == null || !value.isArray()) {
                throw new IllegalStateException("SAP no devolvio un arreglo 'value' al pedir los empleados");
            }
            for (JsonNode fila : value) {
                EmpleadoSap empleado = EmpleadoSap.de(fila);
                if (empleado != null) {
                    empleados.add(empleado);
                }
            }
            if (!hayOtraPagina(respuesta) || value.isEmpty()) {
                return empleados;
            }
            saltar += value.size();
        }
        throw new IllegalStateException("SAP siguio paginando los empleados despues de "
                + MAX_PAGINAS_EMPLEADOS + " paginas");
    }

    /** Igual que en Dashboard: busca en EmployeesInfo por eMail, solo activos. */
    public JsonNode queryEmployeeByEmail(String email) {
        String escapedEmail = email == null ? "" : email.replace("'", "''");
        String filter = "eMail eq '" + escapedEmail + "' and Active eq 'tYES'";
        return sessionManager.executeWithSession(cookie ->
                sessionManager.getRestClient().get()
                        .uri("/EmployeesInfo?$filter={filter}", filter)
                        .header("Cookie", cookie)
                        .retrieve()
                        .body(JsonNode.class));
    }
}
