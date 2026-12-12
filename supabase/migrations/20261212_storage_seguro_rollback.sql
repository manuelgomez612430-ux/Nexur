-- Vuelta atrás de 20261212_storage_seguro.sql: deja Storage como estaba el 12 dic 2026
-- (subida y reemplazo abiertos a la clave anon). Usar solo si algo se rompe tras aplicarlo.
-- El bucket privado y sus archivos NO se borran: la app nueva sigue leyéndolos.
begin;

drop policy if exists "gm_select_own_folder" on storage.objects;
drop policy if exists "gm_insert_own_folder" on storage.objects;
drop policy if exists "gm_update_own_folder" on storage.objects;
drop policy if exists "gm_delete_own_folder" on storage.objects;

create policy "Subir imagenes publicamente"
on storage.objects for insert
to public
with check (bucket_id = 'gomezmart-imagenes-usuarios');

create policy "Actualizar imagenes publicamente"
on storage.objects for update
to public
using (bucket_id = 'gomezmart-imagenes-usuarios');

create policy "Leer propias imagenes (upsert)"
on storage.objects for select
to public
using (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and coalesce(auth.jwt() ->> 'sub', '') <> ''
  and (owner_id = (auth.jwt() ->> 'sub') or (auth.jwt() ->> 'sub') = any (storage.foldername(name)))
);

commit;
