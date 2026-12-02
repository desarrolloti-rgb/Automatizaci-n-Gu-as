-- Por que una guia ENTREGADA no tiene foto: la cerro el jefe de bodega sin evidencia
-- (POST /api/guias/{id}/entrega-sin-foto), porque el repartidor no pudo sacarla.
--
-- Admite NULL: solo lo tienen las entregadas sin foto. Toma el lugar de la evidencia, asi
-- que una vez escrito no se toca, igual que motivo_rechazo.
ALTER TABLE guia ADD COLUMN motivo_sin_foto VARCHAR(500);
