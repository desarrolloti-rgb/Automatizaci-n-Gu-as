-- Bodega confirmo el envio desde "Samex: revisar" (plan asociacion-envios-samex, A-07): una propuesta, o
-- un envio sin guia al que le escribio el folio de su GD. La decision pasa a GUIA y la guia se trae,
-- marca y asocia en el informe siguiente, como fijada a mano: lo garantizo una persona, asi que la
-- busqueda por numero no le exige el folio entre las referencias del envio.
ALTER TABLE envio_portal ADD COLUMN confirmado_por_bodega BOOLEAN NOT NULL DEFAULT FALSE;
