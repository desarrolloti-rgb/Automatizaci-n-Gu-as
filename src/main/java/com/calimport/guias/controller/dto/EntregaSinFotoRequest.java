package com.calimport.guias.controller.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Por qué bodega da por entregada una guía sin foto.
 *
 * <p>Es <b>obligatorio</b>: la foto es la evidencia de la entrega, y sin ella lo único que queda
 * es la palabra de quien la cerró. 500 caracteres, el largo de la columna.
 */
public record EntregaSinFotoRequest(@NotBlank @Size(max = 500) String motivo) {
}
