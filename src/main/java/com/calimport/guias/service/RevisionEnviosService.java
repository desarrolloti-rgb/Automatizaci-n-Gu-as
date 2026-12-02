package com.calimport.guias.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.calimport.guias.model.DecisionEnvio;
import com.calimport.guias.model.EnvioPortal;
import com.calimport.guias.repository.EnvioPortalRepository;
import com.calimport.guias.utils.ApiException;

/**
 * Lo que bodega ve y hace con los envíos del informe de un transportista externo que no se asocian
 * solos (A-07 del plan {@code asociacion-envios-samex}): las propuestas y los que no tienen guía.
 *
 * <ul>
 *   <li><b>Confirmar</b>: el envío pasa a {@link DecisionEnvio#GUIA}, marcado como confirmado por
 *       bodega. Sin folio, confirma los que ya proponía; con folio, bodega dice cuál es la GD (la que
 *       tiene en el papel). La guía se trae, marca y asocia en el informe siguiente
 *       ({@code AsociacionEnviosService}), como fijada a mano.</li>
 *   <li><b>Descartar</b>: pasa a {@link DecisionEnvio#DESCARTADO} y no vuelve a la lista.</li>
 * </ul>
 */
@Service
public class RevisionEnviosService {

    private static final Logger log = LoggerFactory.getLogger(RevisionEnviosService.class);

    /** La misma ventana que la asociación: lo más viejo ya no se asocia solo. */
    private static final Duration VENTANA = Duration.ofDays(60);

    /** Lo que bodega tiene que mirar. */
    private static final Set<DecisionEnvio> POR_REVISAR = EnumSet.of(DecisionEnvio.PROPUESTA, DecisionEnvio.SIN_GUIA);

    /** Lo que bodega puede confirmar: lo que está por revisar, y lo que descartó y quiere recuperar. */
    private static final Set<DecisionEnvio> CONFIRMABLES = EnumSet.of(DecisionEnvio.PROPUESTA,
            DecisionEnvio.SIN_GUIA, DecisionEnvio.DESCARTADO);

    private final EnvioPortalRepository repository;

    public RevisionEnviosService(EnvioPortalRepository repository) {
        this.repository = repository;
    }

    /** Un envío del informe tal como lo ve bodega. Sin datos personales: el informe no los guarda. */
    public record EnvioPorRevisar(String numero, Instant fechaEmision, String agenciaOrigen, String comunaDestino,
                                  String referencia, List<String> documentos, String estadoPortal,
                                  Instant fechaEntrega, DecisionEnvio decision, String motivo, List<Long> foliosGd,
                                  boolean confirmadoPorBodega) {

        static EnvioPorRevisar de(EnvioPortal envio) {
            return new EnvioPorRevisar(envio.getNumero(), envio.getFechaEmision(), envio.getAgenciaOrigen(),
                    envio.getComunaDestino(), envio.getReferencia(), envio.documentos(), envio.getEstadoPortal(),
                    envio.getFechaEntrega(), envio.getDecision(), envio.getMotivo(), envio.foliosGd(),
                    envio.isConfirmadoPorBodega());
        }
    }

    /**
     * @param ultimoInforme cuándo llegó el último informe del transportista; null si nunca llegó.
     * @param porRevisar las propuestas y los sin guía de la ventana, los más viejos primero.
     * @param traslados y {@code deOtraAgencia}: cuántos de la ventana se ignoraron, para que bodega
     *     vea que no se perdieron.
     * @param descartados los que bodega descartó en la ventana (también el envío de una guía que quitó
     *     del portal, A-16), los últimos descartados primero: confirmarlos es como se deshace.
     */
    public record InformeVista(Instant ultimoInforme, List<EnvioPorRevisar> porRevisar, int traslados,
                               int deOtraAgencia, List<EnvioPorRevisar> descartados) {
    }

    @Transactional(readOnly = true)
    public InformeVista vista(String transportista, Instant ahora) {
        List<EnvioPortal> ventana = repository
                .findByTransportistaAndFechaEmisionAfterOrderByNumero(transportista, ahora.minus(VENTANA));
        List<EnvioPorRevisar> porRevisar = ventana.stream()
                .filter(e -> POR_REVISAR.contains(e.getDecision()))
                .sorted(Comparator.comparing(EnvioPortal::getFechaEmision).thenComparing(EnvioPortal::getNumero))
                .map(EnvioPorRevisar::de)
                .toList();
        Instant ultimoInforme = repository.findTopByTransportistaOrderByUltimaVezDesc(transportista)
                .map(EnvioPortal::getUltimaVez).orElse(null);
        List<EnvioPorRevisar> descartados = ventana.stream()
                .filter(e -> e.getDecision() == DecisionEnvio.DESCARTADO)
                .sorted(Comparator.comparing(EnvioPortal::getDecididoEn, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(EnvioPortal::getNumero))
                .map(EnvioPorRevisar::de)
                .toList();
        return new InformeVista(ultimoInforme, porRevisar, contar(ventana, DecisionEnvio.TRASLADO),
                contar(ventana, DecisionEnvio.OTRA_AGENCIA), descartados);
    }

    private static int contar(List<EnvioPortal> envios, DecisionEnvio decision) {
        return (int) envios.stream().filter(e -> e.getDecision() == decision).count();
    }

    /**
     * @param folio el de la GD que bodega ve en el papel; null para confirmar los que el envío ya
     *     proponía.
     * @throws ApiException 404 si no existe el envío; 409 si no está por revisar ni descartado; 400 si
     *     falta el folio (no proponía ninguno) o no puede ser un folio.
     */
    @Transactional
    public EnvioPorRevisar confirmar(String transportista, String numero, Long folio, Instant ahora) {
        EnvioPortal envio = buscar(transportista, numero);
        if (envio.getDecision() == DecisionEnvio.GUIA && envio.isConfirmadoPorBodega()
                && (folio == null || envio.foliosGd().equals(List.of(folio)))) {
            // Ya confirmado: confirmar dos veces da lo mismo.
            return EnvioPorRevisar.de(envio);
        }
        if (!CONFIRMABLES.contains(envio.getDecision())) {
            throw new ApiException(HttpStatus.CONFLICT, "El envío " + numero + " no está por revisar ("
                    + envio.getDecision() + ")");
        }
        List<Long> folios;
        if (folio != null) {
            // FolioNumber es un entero de 32 bits en SAP (revisión R-03).
            if (folio <= 0 || folio > Integer.MAX_VALUE) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "El folio " + folio + " no puede ser el de una GD");
            }
            folios = List.of(folio);
        } else {
            folios = envio.foliosGd();
            if (folios.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST,
                        "El envío " + numero + " no propone ninguna GD: hay que decir el folio");
            }
        }
        envio.confirmarPorBodega(folios, ahora);
        log.info("Bodega confirmo el envio {} de {} con la GD folio {}", numero, transportista, folios);
        return EnvioPorRevisar.de(repository.save(envio));
    }

    /** @throws ApiException 404 si no existe el envío; 409 si no está por revisar. */
    @Transactional
    public EnvioPorRevisar descartar(String transportista, String numero, Instant ahora) {
        EnvioPortal envio = buscar(transportista, numero);
        if (envio.getDecision() == DecisionEnvio.DESCARTADO) {
            return EnvioPorRevisar.de(envio);
        }
        if (!POR_REVISAR.contains(envio.getDecision())) {
            throw new ApiException(HttpStatus.CONFLICT, "El envío " + numero + " no está por revisar ("
                    + envio.getDecision() + ")");
        }
        envio.decidir(DecisionEnvio.DESCARTADO, "descartado por bodega", envio.foliosGd(), ahora);
        log.info("Bodega descarto el envio {} de {}", numero, transportista);
        return EnvioPorRevisar.de(repository.save(envio));
    }

    private EnvioPortal buscar(String transportista, String numero) {
        return repository.findByTransportistaAndNumero(transportista, numero)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                        "No hay un envío " + numero + " de " + transportista));
    }
}
