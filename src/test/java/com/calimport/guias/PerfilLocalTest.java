package com.calimport.guias;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.calimport.guias.service.AlmacenamientoFotos;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * El MVP de punta a punta con el perfil local real: sin SAP y sin GCP. Lo único que se
 * cambia es la base y el directorio de fotos.
 *
 * <p>El perfil local apunta a un Postgres de desarrollo; acá se reemplaza por H2 en memoria
 * (con las mismas migraciones) para que {@code mvnw test} no dependa de que haya un Postgres
 * levantado ni ensucie la base con la que se está probando a mano. Por eso se fijan también
 * driver y credenciales: si solo se cambiara la URL, quedarían los de Postgres.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:perfil-local;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "fotos.directorio=target/test-fotos-local"})
@AutoConfigureMockMvc
@ActiveProfiles("local")
class PerfilLocalTest {

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4};

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode json(MvcResult resultado) throws Exception {
        return mapper.readTree(resultado.getResponse().getContentAsString());
    }

    private String login(String email, String password) throws Exception {
        MvcResult r = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return "Bearer " + json(r).get("token").asString();
    }

    @Test
    void laPantallaDePruebaSeSirveSinToken() throws Exception {
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
    }

    @Test
    void unaContrasenaIncorrectaNoEntra() throws Exception {
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"uno@calimport.local\",\"password\":\"mala\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void bodegaCambiaYQuitaElRepartidorAunqueYaLaHayanRetirado() throws Exception {
        String jefe = login("jefe@calimport.local", "1234");
        String uno = login("uno@calimport.local", "1234");

        // La última pendiente, para no pisar la que usa el flujo completo.
        JsonNode guias = json(mockMvc.perform(get("/api/guias?estado=PENDIENTE").header("Authorization", jefe))
                .andExpect(status().isOk()).andReturn());
        long id = guias.get(guias.size() - 1).get("id").asLong();

        mockMvc.perform(patch("/api/guias/" + id + "/repartidor").header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"repartidorId\": 1}"))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/guias/" + id + "/recepcion").header("Authorization", uno))
                .andExpect(jsonPath("$.recibidaPorRepartidor").value(true));

        // Pasa a otro: vuelve a "por retirar" y el primero ya no la ve.
        mockMvc.perform(patch("/api/guias/" + id + "/repartidor").header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"repartidorId\": 2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repartidorId").value(2))
                .andExpect(jsonPath("$.recibidaPorRepartidor").value(false));
        mockMvc.perform(get("/api/guias").header("Authorization", uno))
                .andExpect(jsonPath("$[?(@.id == " + id + ")]").isEmpty());

        // Y se le puede quitar: queda sin asignar.
        mockMvc.perform(patch("/api/guias/" + id + "/repartidor").header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"repartidorId\": null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repartidorId").isEmpty())
                .andExpect(jsonPath("$.estado").value("PENDIENTE"));
    }

    @Test
    void flujoCompletoBodegaAsignaYElRepartidorRetiraSubeFotoYEntrega() throws Exception {
        String jefe = login("jefe@calimport.local", "1234");
        String token = login("uno@calimport.local", "1234");
        String otro = login("dos@calimport.local", "1234");

        // Bodega ve todas las guías de prueba cargadas al arrancar.
        JsonNode guias = json(mockMvc.perform(get("/api/guias?estado=PENDIENTE").header("Authorization", jefe))
                .andExpect(status().isOk()).andReturn());
        long id = guias.get(0).get("id").asLong();

        // El jefe no aparece entre los que pueden recibir guías.
        mockMvc.perform(get("/api/repartidores?activos=true").header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.email == 'jefe@calimport.local')]").isEmpty());

        // Un repartidor no puede asignarse guías.
        mockMvc.perform(patch("/api/guias/" + id + "/repartidor").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"repartidorId\": 1}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/guias/" + id + "/repartidor").header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"repartidorId\": 1}"))
                .andExpect(status().isOk());

        // El repartidor ve la suya, y no ve ni toca las de otro.
        mockMvc.perform(get("/api/guias").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.repartidorId != 1)]").isEmpty())
                .andExpect(jsonPath("$[?(@.id == " + id + ")]").isNotEmpty());
        mockMvc.perform(get("/api/guias").header("Authorization", otro))
                .andExpect(jsonPath("$[?(@.id == " + id + ")]").isEmpty());
        mockMvc.perform(get("/api/guias?repartidorId=1").header("Authorization", otro))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/guias/" + id + "/recepcion").header("Authorization", otro))
                .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/guias/" + id + "/recepcion").header("Authorization", token))
                .andExpect(jsonPath("$.recibidaPorRepartidor").value(true));

        // Otro repartidor no puede subir evidencia a una guía ajena.
        mockMvc.perform(multipart("/api/guias/" + id + "/foto")
                        .file(new MockMultipartFile("archivo", "guia.jpg", "image/jpeg", JPEG))
                        .header("Authorization", otro))
                .andExpect(status().isForbidden());

        JsonNode foto = json(mockMvc.perform(multipart("/api/guias/" + id + "/foto")
                        .file(new MockMultipartFile("archivo", "guia.jpg", "image/jpeg", JPEG))
                        .header("Authorization", token))
                .andExpect(status().isCreated())
                .andReturn());

        mockMvc.perform(post("/api/guias/" + id + "/entrega").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(foto.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estado").value("ENTREGADA"))
                .andExpect(jsonPath("$.urlFoto").value(foto.get("urlFoto").asString()))
                .andExpect(jsonPath("$.hashFoto").value(foto.get("hashFoto").asString()));

        mockMvc.perform(get(foto.get("urlFoto").asString()).header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(content().bytes(JPEG));

        // Bodega ve el resultado y la evidencia.
        mockMvc.perform(get("/api/guias/" + id).header("Authorization", jefe))
                .andExpect(jsonPath("$.estado").value("ENTREGADA"));
        mockMvc.perform(get(foto.get("urlFoto").asString()).header("Authorization", jefe))
                .andExpect(status().isOk());

        // Y el link que va a SAP abre la misma foto sin token.
        mockMvc.perform(get(AlmacenamientoFotos.rutaPublica(foto.get("urlFoto").asString())))
                .andExpect(status().isOk())
                .andExpect(content().bytes(JPEG));

        // Ya resuelta: no admite otra foto.
        mockMvc.perform(multipart("/api/guias/" + id + "/foto")
                        .file(new MockMultipartFile("archivo", "otra.jpg", "image/jpeg", JPEG))
                        .header("Authorization", token))
                .andExpect(status().isConflict());
    }

    @Test
    void bodegaCierraUnaGuiaDeUnTransportistaSinLectorConSuComprobante() throws Exception {
        String jefe = login("jefe@calimport.local", "1234");
        String uno = login("uno@calimport.local", "1234");
        JsonNode guias = json(mockMvc.perform(get("/api/guias?estado=PENDIENTE").header("Authorization", jefe))
                .andExpect(status().isOk()).andReturn());
        // La penúltima: la última la usa el test de reasignar y la primera el flujo completo.
        long id = guias.get(guias.size() - 2).get("id").asLong();
        long samex = guias.get(guias.size() - 3).get("id").asLong();

        // Sin transportista no se cierra así: la entrega su repartidor.
        mockMvc.perform(multipart("/api/guias/" + id + "/entrega-externa").header("Authorization", jefe))
                .andExpect(status().isConflict());

        mockMvc.perform(patch("/api/guias/" + id + "/transportista").header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"transportista\": \"Transportes Pérez\"}"))
                .andExpect(status().isOk());
        // Solo bodega.
        mockMvc.perform(multipart("/api/guias/" + id + "/entrega-externa").header("Authorization", uno))
                .andExpect(status().isForbidden());

        byte[] pdf = "%PDF-1.4\n%comprobante".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        mockMvc.perform(multipart("/api/guias/" + id + "/entrega-externa")
                        .file(new MockMultipartFile("archivo", "comprobante.pdf", "application/pdf", pdf))
                        .header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estado").value("ENTREGADA"))
                .andExpect(jsonPath("$.transportista").value("Transportes Pérez"))
                .andExpect(jsonPath("$.urlFoto").value(org.hamcrest.Matchers.endsWith(".pdf")));

        // Ya entregada no se cierra de nuevo.
        mockMvc.perform(multipart("/api/guias/" + id + "/entrega-externa").header("Authorization", jefe))
                .andExpect(status().isConflict());

        // Las de SAMEX las cierra su lector, con la prueba de entrega del portal.
        mockMvc.perform(patch("/api/guias/" + samex + "/transportista").header("Authorization", jefe)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"transportista\": \"SAMEX\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(multipart("/api/guias/" + samex + "/entrega-externa").header("Authorization", jefe))
                .andExpect(status().isConflict());
    }

    @Test
    void bodegaEntregaManualUnaGuiaSinRepartidorConFotoOSinElla() throws Exception {
        String jefe = login("jefe@calimport.local", "1234");
        String uno = login("uno@calimport.local", "1234");
        // Del listado completo, que no se achica cuando otro test resuelve una pendiente.
        JsonNode guias = json(mockMvc.perform(get("/api/guias").header("Authorization", jefe))
                .andExpect(status().isOk()).andReturn());
        long conFoto = guias.get(5).get("id").asLong();
        long sinFoto = guias.get(6).get("id").asLong();

        // Solo bodega.
        mockMvc.perform(multipart("/api/guias/" + conFoto + "/entrega-manual")
                        .file(new MockMultipartFile("archivo", "guia.jpg", "image/jpeg", JPEG))
                        .header("Authorization", uno))
                .andExpect(status().isForbidden());
        // Un PDF no es una foto de la entrega.
        mockMvc.perform(multipart("/api/guias/" + conFoto + "/entrega-manual")
                        .file(new MockMultipartFile("archivo", "x.pdf", "application/pdf",
                                "%PDF-1.4".getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                        .header("Authorization", jefe))
                .andExpect(status().isBadRequest());

        JsonNode entregada = json(mockMvc.perform(multipart("/api/guias/" + conFoto + "/entrega-manual")
                        .file(new MockMultipartFile("archivo", "guia.jpg", "image/jpeg", JPEG))
                        .header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estado").value("ENTREGADA"))
                .andExpect(jsonPath("$.motivoSinFoto").doesNotExist())
                .andReturn());
        mockMvc.perform(get(entregada.get("urlFoto").asString()).header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(content().bytes(JPEG));
        // Ya resuelta: no se entrega de nuevo.
        mockMvc.perform(multipart("/api/guias/" + conFoto + "/entrega-manual")
                        .file(new MockMultipartFile("archivo", "guia.jpg", "image/jpeg", JPEG))
                        .header("Authorization", jefe))
                .andExpect(status().isConflict());

        // Sin foto, el motivo es obligatorio.
        mockMvc.perform(multipart("/api/guias/" + sinFoto + "/entrega-manual").header("Authorization", jefe))
                .andExpect(status().isBadRequest());
        // 500 es el largo de motivo_sin_foto: uno más largo es 400, no un error de la base.
        mockMvc.perform(multipart("/api/guias/" + sinFoto + "/entrega-manual").param("motivo", "a".repeat(501))
                        .header("Authorization", jefe))
                .andExpect(status().isBadRequest());
        mockMvc.perform(multipart("/api/guias/" + sinFoto + "/entrega-manual").param("motivo", "Firmó en papel")
                        .header("Authorization", jefe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estado").value("ENTREGADA"))
                .andExpect(jsonPath("$.urlFoto").doesNotExist())
                .andExpect(jsonPath("$.motivoSinFoto").value("Firmó en papel"));
    }

    @Test
    void unRepartidorNoPuedeSincronizarDesdeSap() throws Exception {
        String token = login("dos@calimport.local", "1234");

        mockMvc.perform(post("/api/guias/sincronizar").header("Authorization", token))
                .andExpect(status().isForbidden());
    }

    @Test
    void elLoginDelJefeEmiteUnTokenConSuRol() throws Exception {
        String token = login("jefe@calimport.local", "1234").substring("Bearer ".length());
        String payload = new String(java.util.Base64.getUrlDecoder().decode(token.split("\\.")[1]),
                java.nio.charset.StandardCharsets.UTF_8);

        org.junit.jupiter.api.Assertions.assertEquals("JEFE_BODEGA", mapper.readTree(payload).get("role").asString());
    }

    @Test
    void unJsonMalFormadoEsBadRequestYNo500() throws Exception {
        // Caso real: PowerShell 5.1 le quita las comillas al JSON que se le pasa a curl.exe.
        String token = login("uno@calimport.local", "1234");

        mockMvc.perform(post("/api/guias/1/entrega").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{urlFoto:/api/fotos/x.jpg}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void lasFotosExigenToken() throws Exception {
        mockMvc.perform(get("/api/fotos/guia-1-00000000-0000-0000-0000-000000000000.jpg"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void elLinkPublicoSoloSirveFotosPorSuNombreExacto() throws Exception {
        // Sin token responde, pero un nombre que no existe es 404 y uno con otra forma
        // también: no hay forma de listar ni de salir del bucket.
        mockMvc.perform(get("/api/evidencia/guia-1-00000000-0000-0000-0000-000000000000.jpg"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/evidencia/application.properties"))
                .andExpect(status().isNotFound());
    }

    @Test
    void subirSinElCampoArchivoEsBadRequest() throws Exception {
        String token = login("dos@calimport.local", "1234");

        mockMvc.perform(multipart("/api/guias/1/foto")
                        .file(new MockMultipartFile("otroCampo", "x.jpg", "image/jpeg", JPEG))
                        .header("Authorization", token))
                .andExpect(status().isBadRequest());
    }
}
