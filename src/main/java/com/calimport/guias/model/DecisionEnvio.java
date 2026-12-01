package com.calimport.guias.model;

/**
 * Qué se decidió con un envío del informe de un transportista externo, después de buscar en SAP
 * las GD que nombran sus números de documento (plan {@code asociacion-envios-samex}, D-05).
 */
public enum DecisionEnvio {

    /** Sus folios llevan a GD que pasaron todos los controles: se asocia solo. */
    GUIA,

    /**
     * Hay una GD, pero algo no calza (la comuna, o el folio está también en otro envío): la confirma
     * bodega. Así un folio mal tipeado que da con otra GD real no se cierra solo.
     */
    PROPUESTA,

    /** Ningún número del envío lleva a una GD que sirva: no existe, es de otra fecha o es de dos. */
    SIN_GUIA,

    /** Un traslado entre sucursales sin GD de entrega: no es de la app. */
    TRASLADO,

    /** El transportista lo recibió en una agencia de otra sucursal, que no usa la app. */
    OTRA_AGENCIA,

    /**
     * Bodega lo descartó desde "Samex: revisar": no es de ninguna guía de la app, o lo resolvió por
     * otro lado. No vuelve a la lista ni se clasifica de nuevo; bodega lo puede confirmar después.
     */
    DESCARTADO
}
