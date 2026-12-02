package com.calimport.guias.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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

    /**
     * Anota que la guía sigue sin envío, solo si su seguimiento sigue igual: no encontrado y sin un
     * número fijado por bodega. Es un UPDATE y no un save de lo que se leyó antes, para no pisar un
     * "Fijar número" que bodega hizo entre la lectura y la escritura (revisión R-02 de A-10b).
     *
     * @return 1 si se anotó; 0 si el seguimiento ya cambió.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update EnvioExterno e set e.motivo = :motivo, e.ultimaBusqueda = :ahora
            where e.id = :id and e.resultado = com.calimport.guias.model.ResultadoEnvio.NO_ENCONTRADO
                and e.fijadoAMano = false""")
    int anotarSinEnvio(@Param("id") Long id, @Param("motivo") String motivo, @Param("ahora") Instant ahora);
}
