package com.calimport.guias.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.calimport.guias.model.Guia;
import com.calimport.guias.model.OrigenDireccion;
import com.calimport.guias.sap.FooterDespacho;
import com.calimport.guias.sap.GuiaSap;
import com.calimport.guias.sap.SapClient;

import tools.jackson.databind.JsonNode;

/**
 * Trae las guías de despacho de SAP y las vuelca a la copia local.
 *
 * <p>Es idempotente: correrla dos veces no duplica nada, porque se apoya en
 * {@link GuiaService#sincronizarDesdeSap} — la primera corrida da de alta y las
 * siguientes solo refrescan lo que siga PENDIENTE.
 */
@Service
public class GuiaSyncService {

    private static final Logger log = LoggerFactory.getLogger(GuiaSyncService.class);

    private final SapClient sapClient;
    private final GuiaService guiaService;
    private final String filtroExtra;
    private final boolean udfEstadoLogistico;
    private final List<String> transportistasExternos;

    /**
     * @param transportistasExternos los despachadores externos ("SAMEX") cuyas guías no se
     *     importan: no las lleva un repartidor de Calimport. Vacío, el valor por defecto desde el
     *     2026-12-02, = se importan todas: las del pie SAMEX entran pendientes y el jefe de bodega
     *     las marca, y el informe de Samex las asocia a su envío.
     */
    public GuiaSyncService(SapClient sapClient, GuiaService guiaService,
                            @Value("${guias.sync.filtro-extra:}") String filtroExtra,
                            @Value("${guias.sap.udf-estado-logistico:false}") boolean udfEstadoLogistico,
                            @Value("${guias.sync.transportistas-externos:}") List<String> transportistasExternos) {
        this.sapClient = sapClient;
        this.guiaService = guiaService;
        this.filtroExtra = filtroExtra;
        this.udfEstadoLogistico = udfEstadoLogistico;
        this.transportistasExternos = List.copyOf(transportistasExternos);
    }

    /**
     * Cuántas guías se sincronizaron, cuántas filas de SAP se descartaron por venir
     * incompletas, cuántas se saltaron porque el cliente las retira en local y cuántas
     * porque las lleva un despachador externo.
     *
     * <p>Las que se saltan se cuentan y no se esconden: si el número sorprende, es la señal
     * de que el filtro se está llevando algo que sí había que despachar.
     */
    public record Resultado(int sincronizadas, int descartadas, int retirosEnLocal, int porTransportistaExterno) {
    }

    public Resultado sincronizarDesde(LocalDate desde) {
        return sincronizar(desde, null);
    }

    /**
     * @param hasta última fecha incluida, o {@code null} para no acotar por arriba.
     */
    public Resultado sincronizar(LocalDate desde, LocalDate hasta) {
        JsonNode respuesta = sapClient.fetchGuiasDeDespacho(desde, hasta, filtroExtra, udfEstadoLogistico);

        JsonNode value = respuesta == null ? null : respuesta.get("value");
        if (value == null || !value.isArray()) {
            log.warn("SAP no devolvio un arreglo 'value' al pedir guias desde {}", desde);
            return new Resultado(0, 0, 0, 0);
        }

        List<GuiaSap> guias = new ArrayList<>();
        int descartadas = 0;
        int retiros = 0;
        int externas = 0;
        // Estas dos van solo al log y no a la respuesta: son ventas que nadie lleva y documentos
        // internos de SAP, no algo que bodega tenga que revisar. De las cerradas queda el folio,
        // para poder responder por que no llego una guia si el pie se escribio de otra forma.
        List<String> cerradasSinDespacho = new ArrayList<>();
        int anulaciones = 0;
        for (JsonNode fila : value) {
            // El documento que SAP crea al anular una guia trae los datos de la original, y puede
            // traer su mismo pie: sin esto entraria como una guia mas. La anulada en si ya no
            // llega (Cancelled eq 'tNO' en SapClient).
            if (esAnulacion(fila)) {
                anulaciones++;
                continue;
            }
            // El retiro en local y el despachador externo se miran antes de mapear: esas
            // guias no las lleva un repartidor de Calimport, asi que no tiene sentido ni
            // geocodificarlas ni mostrarlas en la lista de reparto.
            FooterDespacho pie = FooterDespacho.de(textoDe(fila, "ClosingRemarks"));
            if (pie.esRetiroEnLocal()) {
                retiros++;
                continue;
            }
            if (pie.vaPorTransportista(transportistasExternos)) {
                externas++;
                continue;
            }
            // Una guia cerrada en SAP entra solo si el pie dice despacho: "guia y factura" la
            // cierra al facturarla, antes de que salga el camion, y casi todas las demas cerradas
            // son ventas que nadie lleva. A las abiertas no se les pide nada nuevo: su direccion
            // puede venir solo en la ficha del cliente.
            //
            // No hay excepcion por serie, y es a proposito: medido en PRODUCTIVO (serie 11, del
            // 17-11 al 01-12-2026), de 142 cerradas el pie ya reconoce todos los despachos, y las 2
            // que no dicen despacho eran una refacturacion y un trabajo de taller, no entregas.
            if (estaCerrada(fila) && !pie.diceDespacho()) {
                cerradasSinDespacho.add(identificador(fila));
                continue;
            }
            GuiaSap guia = mapear(fila);
            if (guia == null) {
                descartadas++;
                continue;
            }
            guias.add(guia);
        }

        for (GuiaSap guia : guias) {
            guiaService.sincronizarDesdeSap(guia);
        }

        log.info("Sincronizacion {} a {}: {} guias, {} filas descartadas, {} de retiro en local, "
                        + "{} de despachador externo, {} cerradas sin despacho, {} anulaciones",
                desde, hasta == null ? "hoy" : hasta, guias.size(), descartadas, retiros, externas,
                cerradasSinDespacho.size(), anulaciones);
        if (!cerradasSinDespacho.isEmpty()) {
            log.info("Guias cerradas en SAP que no se importan porque el pie no dice despacho: {}",
                    resumen(cerradasSinDespacho));
        }
        return new Resultado(guias.size(), descartadas, retiros, externas);
    }

    /**
     * Importa una GD tal como la trae SAP, sin los filtros de la sincronización (serie, retiro en
     * local, transportista externo, cerrada sin despacho). Es para la GD que nombra un envío de un
     * transportista externo (plan {@code asociacion-envios-samex}): que el envío exista ya prueba que
     * salió. Pasa por el mismo mapeo, así queda igual que una sincronizada, y es idempotente por
     * DocEntry, como la sincronización.
     *
     * @return la guía, o null si la fila no sirve: el documento de anulación, o sin DocEntry o folio.
     */
    public Guia importarSinFiltros(JsonNode fila) {
        if (esAnulacion(fila)) {
            return null;
        }
        GuiaSap guia = mapear(fila);
        return guia == null ? null : guiaService.sincronizarDesdeSap(guia);
    }

    /** Tope de folios por línea de log: un rango largo puede traer cientos de ventas de mesón. */
    private static final int MAX_FOLIOS_EN_LOG = 50;

    private static String resumen(List<String> folios) {
        if (folios.size() <= MAX_FOLIOS_EN_LOG) {
            return String.join(", ", folios);
        }
        return String.join(", ", folios.subList(0, MAX_FOLIOS_EN_LOG))
                + " y " + (folios.size() - MAX_FOLIOS_EN_LOG) + " mas";
    }

    /** El folio, que es lo que bodega busca; el DocEntry si la fila no lo trae. */
    private static String identificador(JsonNode fila) {
        String folio = textoDe(fila, "FolioNumber");
        return folio.isEmpty() ? "DocEntry " + textoDe(fila, "DocEntry") : "folio " + folio;
    }

    /**
     * Cerrada en SAP. Una fila sin el campo se toma como abierta, que es como se trataron todas
     * mientras la consulta exigió guías abiertas.
     */
    private static boolean estaCerrada(JsonNode fila) {
        String estado = textoDe(fila, "DocumentStatus");
        return !estado.isEmpty() && !"bost_Open".equals(estado);
    }

    /**
     * La guía anulada, o el documento de anulación que SAP crea al anularla: {@code CancelStatus}
     * distinto de {@code csNo}. Sin el campo se toma como vigente, igual que en el informe del
     * Panel de Facturadores.
     */
    private static boolean esAnulacion(JsonNode fila) {
        String estado = textoDe(fila, "CancelStatus");
        return !estado.isEmpty() && !"csNo".equals(estado);
    }

    /**
     * Devuelve null si la fila no sirve. Sin DocEntry no hay forma de identificar la guía,
     * y sin folio el repartidor no podría cuadrarla con el papel que lleva: en ambos casos
     * es preferible saltarla y dejar registro, antes que guardar una guía a medias.
     */
    private GuiaSap mapear(JsonNode fila) {
        if (!fila.hasNonNull("DocEntry") || !fila.hasNonNull("FolioNumber")) {
            log.warn("Fila de SAP sin DocEntry o FolioNumber, se ignora: {}", fila);
            return null;
        }
        String pie = textoDe(fila, "ClosingRemarks");
        FooterDespacho footer = FooterDespacho.de(pie);
        boolean delPie = footer.direccionUbicable();

        return new GuiaSap(
                fila.get("DocEntry").asInt(),
                fila.get("FolioNumber").asLong(),
                recortar(textoDe(fila, "CardName"), 255),
                recortar(normalizarDireccion(delPie ? footer.direccion() : direccionDeLogistica(fila)), 255),
                delPie ? OrigenDireccion.FOOTER : OrigenDireccion.LOGISTICA,
                // Comments y el pie son dos campos distintos de SAP y se guardan por
                // separado: mezclarlos deja un texto que no es ninguno de los dos y que
                // despues no hay forma de volver a separar.
                recortar(unirLineas(textoDe(fila, "Comments"), " "), 2000),
                recortar(unirLineas(pie, " "), 2000),
                recortar(normalizarDireccion(footer.direccion()), 255),
                recortar(footer.horario(), 255),
                fechaDe(fila, "DocDate"),
                // Null si viene vacío: una fila sin el campo y una con el campo en blanco son lo mismo.
                vacioANull(recortar(textoDe(fila, "U_Despachador"), 50)));
    }

    private static String vacioANull(String texto) {
        return texto.isEmpty() ? null : texto;
    }

    /**
     * Según la versión del Service Layer, DocDate llega como "2026-09-23" o como
     * "2026-09-23T00:00:00Z"; en los dos casos la fecha son los primeros diez caracteres.
     * Una fecha ilegible deja null en vez de descartar la guía: ordenar es secundario.
     */
    private static LocalDate fechaDe(JsonNode fila, String campo) {
        String texto = textoDe(fila, campo);
        if (texto.length() < 10) {
            return null;
        }
        try {
            return LocalDate.parse(texto.substring(0, 10));
        } catch (DateTimeParseException e) {
            log.warn("{} ilegible en la guia {}: {}", campo, fila.get("DocEntry"), texto);
            return null;
        }
    }

    /**
     * La direccion de la pestana Logistica del documento, que sale de la ficha del cliente.
     * Solo se usa cuando el pie no trae una que se pueda ubicar: es la que puede estar
     * desactualizada, y por eso la guia queda marcada con {@link OrigenDireccion#LOGISTICA}
     * para que bodega la confirme contra el pie.
     *
     * <p>En SAP {@code Address} es la direccion de <b>facturacion</b> y {@code Address2} la
     * de <b>despacho</b> — lo confirma el AddressExtension del documento, donde
     * ShipToStreet coincide con Address2 y BillToStreet con Address. Usar Address mandaria
     * al repartidor a donde se emite la factura; solo se recurre a ella cuando el cliente
     * no tiene direccion de despacho aparte y Address2 viene vacia.
     */
    private static String direccionDeLogistica(JsonNode fila) {
        String despacho = textoDe(fila, "Address2");
        return despacho.isEmpty() ? textoDe(fila, "Address") : despacho;
    }

    /**
     * Corta lo que no cabe en su columna. Un texto de SAP mas largo que la columna no
     * guarda una guia recortada: lanza, y esa excepcion se lleva por delante la
     * sincronizacion completa. Un comentario cortado es mucho mejor que ninguna guia.
     */
    private static String recortar(String texto, int largo) {
        return texto.length() <= largo ? texto : texto.substring(0, largo);
    }

    private static String textoDe(JsonNode fila, String campo) {
        return fila.hasNonNull(campo) ? fila.get(campo).asText("").trim() : "";
    }

    /**
     * SAP trae las direcciones con retornos de carro sueltos ({@code \r}, sin {@code \n}) y
     * lineas vacias: "SAN NICOLAS 630\r\r SANTIAGO\rCHILE". Tal cual, en el celular del
     * repartidor se ve todo pegoteado en una linea. Se parte por los saltos y se rearma
     * separando por comas.
     *
     * <p>El punto final se saca: las del pie del documento vienen escritas como frase
     * ("..., PEÑAFLOR.") y ese punto viaja tal cual a la consulta del geocodificador.
     */
    private static String normalizarDireccion(String direccion) {
        return unirLineas(direccion, ", ").replaceAll("\\.+$", "").trim();
    }

    private static String unirLineas(String texto, String separador) {
        if (texto == null || texto.isBlank()) {
            return "";
        }
        // Tambien por tabulacion: el pie del documento separa sus secciones con "\t\r".
        return java.util.Arrays.stream(texto.split("[\\t\\r\\n]+"))
                .map(String::trim)
                .filter(parte -> !parte.isEmpty())
                .reduce((a, b) -> a + separador + b)
                .orElse("");
    }
}
