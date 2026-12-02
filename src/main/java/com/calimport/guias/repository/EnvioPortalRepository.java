package com.calimport.guias.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.calimport.guias.model.EnvioPortal;

@Repository
public interface EnvioPortalRepository extends JpaRepository<EnvioPortal, Long> {

    Optional<EnvioPortal> findByTransportistaAndNumero(String transportista, String numero);

    /** Los envíos de un informe que ya estaban guardados, en una sola consulta. */
    List<EnvioPortal> findByTransportistaAndNumeroIn(String transportista, Collection<String> numeros);

    /** El envío que llegó en el último informe: su {@code ultimaVez} es cuándo llegó ese informe. */
    Optional<EnvioPortal> findTopByTransportistaOrderByUltimaVezDesc(String transportista);

    /** Los envíos emitidos desde una fecha, con cualquier decisión. */
    List<EnvioPortal> findByTransportistaAndFechaEmisionAfterOrderByNumero(String transportista, Instant desde);

    /** Los que falta decidir: nuevos, o que quedaron sin decidir porque SAP no respondió. */
    List<EnvioPortal> findByTransportistaAndDecisionIsNullOrderByNumero(String transportista);

    /**
     * Los ya decididos que nombran alguna GD, desde una fecha: contra ellos se busca un folio que
     * aparezca en dos envíos.
     */
    List<EnvioPortal> findByTransportistaAndFoliosGdIsNotNullAndFechaEmisionAfter(String transportista,
                                                                                  Instant desde);
}
