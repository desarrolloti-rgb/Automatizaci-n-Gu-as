package com.calimport.guias.controller.dto;

/**
 * Bodega confirma un envío del informe del transportista (A-07 del plan asociacion-envios-samex).
 *
 * @param folio el de la GD que bodega ve en el papel; {@code null} para confirmar los folios que el
 *     envío ya proponía.
 */
public record ConfirmarEnvioRequest(Long folio) {
}
