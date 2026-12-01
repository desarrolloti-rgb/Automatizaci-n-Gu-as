package com.calimport.guias.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.calimport.guias.model.EnvioExterno;

@Repository
public interface EnvioExternoRepository extends JpaRepository<EnvioExterno, Long> {

    Optional<EnvioExterno> findByGuiaId(Long guiaId);

    List<EnvioExterno> findByGuiaIdIn(Collection<Long> guiaIds);

    List<EnvioExterno> findByTransportista(String transportista);

    /**
     * Los seguimientos con ese número de envío. Puede haber más de uno: un envío puede llevar varias
     * guías (V18), y una búsqueda sin resolver conserva el último número que vio.
     */
    List<EnvioExterno> findByTransportistaAndNumero(String transportista, String numero);

    /** Los seguimientos de los envíos de un informe, en una sola consulta. */
    List<EnvioExterno> findByTransportistaAndNumeroIn(String transportista, Collection<String> numeros);
}
