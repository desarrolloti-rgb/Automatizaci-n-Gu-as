package com.calimport.guias.service;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Por defecto la sincronización no salta ningún transportista externo (A-10b del plan
 * asociacion-envios-samex): las guías del pie SAMEX entran al portal para que el jefe de bodega las
 * marque, y el informe de Samex las asocia. Con SAMEX en la lista, el jefe no las vería.
 */
@SpringBootTest
class TransportistasExternosPorDefectoTest {

    @Autowired
    private GuiaSyncService guiaSyncService;

    @Test
    void laSincronizacionNoSaltaNingunTransportistaSinConfigurar() {
        GuiaSyncService servicio = AopTestUtils.getTargetObject(guiaSyncService);

        assertEquals(List.of(), ReflectionTestUtils.getField(servicio, "transportistasExternos"));
    }

    @Test
    void elDefectoDeApplicationPropertiesTambienEsVacio() throws IOException {
        // Los tests leen su propio application.properties: el de la app se mira aparte.
        Properties propiedades = new Properties();
        try (InputStream archivo = new FileInputStream("src/main/resources/application.properties")) {
            propiedades.load(archivo);
        }

        assertEquals("${GUIAS_SYNC_TRANSPORTISTAS_EXTERNOS:}",
                propiedades.getProperty("guias.sync.transportistas-externos"));
    }
}
