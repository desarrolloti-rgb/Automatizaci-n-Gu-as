package com.calimport.guias.model;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * Un envío de un transportista externo (SAMEX) tal como lo lista su portal en el "Reporte envios
 * completo". Una fila por envío, que el lector manda en cada corrida y se refresca.
 *
 * <p>A diferencia de {@link EnvioExterno}, que es el envío de una guía, acá están también los envíos
 * que todavía no tienen guía: de sus {@link #documentos()} sale el folio que se busca en SAP. No
 * guarda datos personales: el lector descarta el destinatario, quien recibió y su RUT.
 */
@Entity
public class EnvioPortal {

    /** Cómo se guardan los números de documento en una sola columna. */
    private static final String SEPARADOR = ", ";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String transportista;

    /** El número de envío ("N° OT" en el informe de Samex). */
    @Column(nullable = false, length = 30)
    private String numero;

    /** Cuándo se creó el envío en el portal. */
    @Column(nullable = false)
    private Instant fechaEmision;

    /** La agencia del transportista que lo recibió (SANTIAGO, CONCEPCION…). */
    @Column(length = 100)
    private String agenciaOrigen;

    @Column(length = 100)
    private String comunaDestino;

    @Column(length = 100)
    private String servicio;

    /** La primera referencia, escrita a mano ("CLIENTE FINAL", "TRASLADO SUCURSAL"). */
    @Column(length = 200)
    private String referencia;

    /** Los números de documento, separados por coma: entre ellos va el folio de la GD. */
    @Column(length = 500)
    private String documentos;

    /** Lo que dice el portal, tal cual ("Entregada", "En Reparto"). */
    @Column(length = 200)
    private String estadoPortal;

    /** Cuándo lo entregó el transportista. Null mientras no lo entregue. */
    private Instant fechaEntrega;

    private Integer bultos;

    @Column(nullable = false)
    private Instant primeraVez;

    @Column(nullable = false)
    private Instant ultimaVez;

    /** Qué se decidió con el envío. Null mientras no se decide (nuevo, o SAP no respondió). */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private DecisionEnvio decision;

    /** Por qué no quedó en {@link DecisionEnvio#GUIA}: es lo que ve bodega. */
    @Column(length = 500)
    private String motivo;

    /** Los folios de las GD que nombra el envío y que pasaron los controles, separados por coma. */
    @Column(length = 200)
    private String foliosGd;

    private Instant decididoEn;

    /**
     * Bodega lo confirmó (A-07): la guía se asocia como fijada a mano, porque lo garantizó una persona
     * y no el folio entre las referencias.
     */
    @Column(nullable = false)
    private boolean confirmadoPorBodega;

    protected EnvioPortal() {
    }

    /** Bodega confirmó que el envío es de las GD con esos folios: se asocia en el informe siguiente. */
    public void confirmarPorBodega(List<Long> folios, Instant ahora) {
        decidir(DecisionEnvio.GUIA, null, folios, ahora);
        this.confirmadoPorBodega = true;
    }

    public boolean isConfirmadoPorBodega() {
        return confirmadoPorBodega;
    }

    /** Anota la decisión. {@code folios} son los de las GD que la sostienen; vacío si no hay. */
    public void decidir(DecisionEnvio decision, String motivo, List<Long> folios, Instant ahora) {
        this.decision = decision;
        this.motivo = motivo == null || motivo.length() <= 500 ? motivo : motivo.substring(0, 500);
        this.foliosGd = folios == null || folios.isEmpty() ? null
                : String.join(SEPARADOR, folios.stream().map(String::valueOf).toList());
        this.decididoEn = ahora;
    }

    /** Los folios de las GD del envío, en orden. */
    public List<Long> foliosGd() {
        if (foliosGd == null || foliosGd.isBlank()) {
            return List.of();
        }
        return Arrays.stream(foliosGd.split(SEPARADOR)).map(Long::valueOf).toList();
    }

    public EnvioPortal(String transportista, String numero, Instant ahora) {
        this.transportista = transportista;
        this.numero = numero;
        this.primeraVez = ahora;
        this.ultimaVez = ahora;
    }

    /** Los números de documento como lista, en el orden en que vinieron. */
    public List<String> documentos() {
        if (documentos == null || documentos.isBlank()) {
            return List.of();
        }
        return Arrays.stream(documentos.split(SEPARADOR)).filter(d -> !d.isBlank()).toList();
    }

    /** Guarda los números de documento ya validados; sin ninguno, null. */
    public void setDocumentos(List<String> numeros) {
        this.documentos = numeros == null || numeros.isEmpty() ? null : String.join(SEPARADOR, numeros);
    }

    public Long getId() {
        return id;
    }

    public String getTransportista() {
        return transportista;
    }

    public String getNumero() {
        return numero;
    }

    public Instant getFechaEmision() {
        return fechaEmision;
    }

    public void setFechaEmision(Instant fechaEmision) {
        this.fechaEmision = fechaEmision;
    }

    public String getAgenciaOrigen() {
        return agenciaOrigen;
    }

    public void setAgenciaOrigen(String agenciaOrigen) {
        this.agenciaOrigen = agenciaOrigen;
    }

    public String getComunaDestino() {
        return comunaDestino;
    }

    public void setComunaDestino(String comunaDestino) {
        this.comunaDestino = comunaDestino;
    }

    public String getServicio() {
        return servicio;
    }

    public void setServicio(String servicio) {
        this.servicio = servicio;
    }

    public String getReferencia() {
        return referencia;
    }

    public void setReferencia(String referencia) {
        this.referencia = referencia;
    }

    /** La columna tal cual, separada por coma. Para la lista, {@link #documentos()}. */
    public String getDocumentos() {
        return documentos;
    }

    public String getEstadoPortal() {
        return estadoPortal;
    }

    public void setEstadoPortal(String estadoPortal) {
        this.estadoPortal = estadoPortal;
    }

    public Instant getFechaEntrega() {
        return fechaEntrega;
    }

    public void setFechaEntrega(Instant fechaEntrega) {
        this.fechaEntrega = fechaEntrega;
    }

    public Integer getBultos() {
        return bultos;
    }

    public void setBultos(Integer bultos) {
        this.bultos = bultos;
    }

    public Instant getPrimeraVez() {
        return primeraVez;
    }

    public Instant getUltimaVez() {
        return ultimaVez;
    }

    public void setUltimaVez(Instant ultimaVez) {
        this.ultimaVez = ultimaVez;
    }

    public DecisionEnvio getDecision() {
        return decision;
    }

    public String getMotivo() {
        return motivo;
    }

    /** La columna tal cual, separada por coma. Para la lista, {@link #foliosGd()}. */
    public String getFoliosGd() {
        return foliosGd;
    }

    public Instant getDecididoEn() {
        return decididoEn;
    }
}
