-- Un envio del transportista puede llevar varias guias: en noviembre de 2026, 2 de 68 envios de Samex
-- llevaban dos GD (plan asociacion-envios-samex, D-06). El numero de envio deja de ser unico; cada guia
-- sigue teniendo una sola fila (uq_envio_externo_guia).
--
-- Lo que cuidaba la restriccion (que dos guias no queden con el mismo envio por error) lo cuida ahora
-- EnviosExternosService: un envio se comparte solo si sus referencias nombran el folio de todas sus
-- guias, y "Fijar numero" sigue rechazando el numero de otra guia.
ALTER TABLE envio_externo DROP CONSTRAINT uq_envio_externo_numero;
CREATE INDEX ix_envio_externo_numero ON envio_externo (transportista, numero);
