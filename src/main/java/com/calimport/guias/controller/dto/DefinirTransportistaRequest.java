package com.calimport.guias.controller.dto;

/**
 * El transportista externo que lleva la guía, o {@code null} para quitárselo. Puede ser uno de
 * {@code guias.transportistas} (las mayúsculas y los espacios de más no importan: queda como en la
 * lista) o uno escrito a mano ("Otro"), de hasta 25 caracteres, lo que cabe en U_Despachador.
 */
public record DefinirTransportistaRequest(String transportista) {
}
