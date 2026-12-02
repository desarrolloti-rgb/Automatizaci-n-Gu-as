-- A-16 del plan asociacion-envios-samex: bodega puede quitar del portal una guia que trajo el
-- informe de Samex y que no le corresponde (las de las series 71 y 72 que despacha Santiago).
--
-- traida_por_informe: la importo el informe del transportista, no la sincronizacion. Solo esas se
-- pueden quitar: una de la sincronizacion volveria con la sincronizacion siguiente. El defecto
-- false vale para todas las anteriores, porque la importacion nunca estuvo encendida.
--
-- quitada_en: cuando bodega la quito del portal; null = esta en el portal. La fila no se borra:
-- el aviso a SAP (P, sin despachador) se reintenta a partir de ella, y con ella un envio nuevo que
-- la nombre la encuentra en vez de traerla de nuevo.
ALTER TABLE guia ADD COLUMN traida_por_informe BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE guia ADD COLUMN quitada_en TIMESTAMP WITH TIME ZONE;
