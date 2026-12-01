-- Que se decidio con cada envio del informe del transportista, despues de buscar en SAP las GD que
-- nombran sus numeros de documento (plan asociacion-envios-samex, D-05). NULL mientras no se decide:
-- un envio nuevo, o uno que quedo sin decidir porque SAP no respondio, se decide en la corrida
-- siguiente.
--
-- decision: GUIA (se asocia solo), PROPUESTA (decide bodega), SIN_GUIA, TRASLADO u OTRA_AGENCIA.
-- VARCHAR y no entero, como estado en guia.
ALTER TABLE envio_portal ADD COLUMN decision VARCHAR(20);
-- Por que no quedo en GUIA: es lo que ve bodega.
ALTER TABLE envio_portal ADD COLUMN motivo VARCHAR(500);
-- Los folios de las GD que nombra el envio y que pasaron los controles, separados por coma.
ALTER TABLE envio_portal ADD COLUMN folios_gd VARCHAR(200);
ALTER TABLE envio_portal ADD COLUMN decidido_en TIMESTAMP WITH TIME ZONE;
