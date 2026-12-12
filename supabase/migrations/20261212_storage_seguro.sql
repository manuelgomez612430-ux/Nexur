-- =====================================================================================
-- GoMezMart · Supabase Storage seguro (12 dic 2026). NO aplicado todavía.
-- Ejecutar completo en Supabase → SQL Editor, de una vez (va en una transacción).
-- Vuelta atrás: supabase/migrations/20261212_storage_seguro_rollback.sql
--
-- Qué cambia:
--   A) Bucket público `gomezmart-imagenes-usuarios` (catálogo): sigue público para VER las fotos
--      (el Mercado y los invitados no cambian), pero ya no se puede SUBIR, REEMPLAZAR ni BORRAR
--      con la clave anon. Cada cuenta solo escribe en su carpeta (segundo segmento = su uid);
--      los colaboradores, en users/{dueño}/products|hotel_rooms|hotel_extras.
--   B) Bucket nuevo PRIVADO `gomezmart-privado` para chat_images, temp_chat_media, chat_backups
--      y reports: nadie lo descarga por URL pública; la app comparte un enlace firmado que vence.
--      La app nueva lo usa sola en cuanto existe; si no existe, sigue con el público.
--
-- Antes de ejecutar (si no, las subidas de versiones viejas fallan):
--   1. Integración Firebase Auth en Supabase (Third-party Auth, proyecto naxor-9d571): YA activa
--      (12 dic: las subidas recientes llegan con owner_id = uid de la carpeta).
--   2. Función `ensureSupabaseRoleClaim` desplegada: YA (la usa la app desde la v86).
--   3. Las versiones anteriores a la 86 (1.5.73) suben con la clave anon: subir
--      `min_version_code` en app_config a 86 o más ANTES de ejecutar esto.
-- =====================================================================================

begin;

-- 1) Funciones auxiliares -------------------------------------------------------------

create or replace function public.gm_is_firebase_user()
returns boolean
language sql stable
as $$
  select coalesce(auth.jwt() ->> 'iss', '') = 'https://securetoken.google.com/naxor-9d571'
     and coalesce(auth.jwt() ->> 'sub', '') <> '';
$$;

create or replace function public.gm_allowed_prefix(object_name text)
returns boolean
language sql immutable
as $$
  select (storage.foldername(object_name))[1] = any (array[
    'profiles', 'logos', 'covers', 'sections', 'header_bg', 'desc_bg', 'misc',
    'users', 'chat_backups', 'chat_images', 'reports', 'temp_chat_media', 'stores'
  ]);
$$;

create or replace function public.gm_owns_folder(object_name text)
returns boolean
language sql stable
as $$
  select public.gm_is_firebase_user()
     and public.gm_allowed_prefix(object_name)
     and (storage.foldername(object_name))[2] = auth.jwt() ->> 'sub';
$$;

create or replace function public.gm_collaborates_in_folder(object_name text)
returns boolean
language sql stable
as $$
  select public.gm_is_firebase_user()
     and (storage.foldername(object_name))[1] = 'users'
     and coalesce(auth.jwt() -> 'stores', '[]'::jsonb) ? (storage.foldername(object_name))[2]
     and (storage.foldername(object_name))[3] = any (array['products', 'hotel_rooms', 'hotel_extras']);
$$;

create or replace function public.gm_owns_private_folder(object_name text)
returns boolean
language sql stable
as $$
  select public.gm_is_firebase_user()
     and (storage.foldername(object_name))[1] = any (array[
           'chat_backups', 'chat_images', 'temp_chat_media', 'reports'
         ])
     and (storage.foldername(object_name))[2] = auth.jwt() ->> 'sub';
$$;

-- Destinatario de una foto en tránsito: temp_chat_media/{remitente}/{destinatario}/...
create or replace function public.gm_is_temp_media_recipient(object_name text)
returns boolean
language sql stable
as $$
  select public.gm_is_firebase_user()
     and (storage.foldername(object_name))[1] = 'temp_chat_media'
     and (storage.foldername(object_name))[3] = auth.jwt() ->> 'sub';
$$;

-- 2) Quitar las políticas permisivas que hoy están activas -------------------------------
--    (12 dic 2026: INSERT y UPDATE para el rol `public`, o sea la clave anon, en todo el bucket)
drop policy if exists "Subir imagenes publicamente" on storage.objects;
drop policy if exists "Actualizar imagenes publicamente" on storage.objects;
drop policy if exists "Leer propias imagenes (upsert)" on storage.objects;

-- 3) Bucket público (catálogo): solo el dueño de la carpeta escribe -----------------------
drop policy if exists "gm_select_own_folder" on storage.objects;
create policy "gm_select_own_folder"
on storage.objects for select
to authenticated
using (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and (public.gm_owns_folder(name) or public.gm_collaborates_in_folder(name))
);

drop policy if exists "gm_insert_own_folder" on storage.objects;
create policy "gm_insert_own_folder"
on storage.objects for insert
to authenticated
with check (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and (public.gm_owns_folder(name) or public.gm_collaborates_in_folder(name))
);

drop policy if exists "gm_update_own_folder" on storage.objects;
create policy "gm_update_own_folder"
on storage.objects for update
to authenticated
using (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and (public.gm_owns_folder(name) or public.gm_collaborates_in_folder(name))
)
with check (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and (public.gm_owns_folder(name) or public.gm_collaborates_in_folder(name))
);

drop policy if exists "gm_delete_own_folder" on storage.objects;
create policy "gm_delete_own_folder"
on storage.objects for delete
to authenticated
using (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and (
    public.gm_owns_folder(name)
    or public.gm_collaborates_in_folder(name)
    or public.gm_is_temp_media_recipient(name)
  )
);

-- 4) Bucket privado para chats, respaldos y reportes ------------------------------------
insert into storage.buckets (id, name, public, file_size_limit)
values ('gomezmart-privado', 'gomezmart-privado', false, 26214400)
on conflict (id) do update set public = false;

drop policy if exists "gm_private_select" on storage.objects;
create policy "gm_private_select"
on storage.objects for select
to authenticated
using (
  bucket_id = 'gomezmart-privado'
  and (public.gm_owns_private_folder(name) or public.gm_is_temp_media_recipient(name))
);

drop policy if exists "gm_private_insert" on storage.objects;
create policy "gm_private_insert"
on storage.objects for insert
to authenticated
with check (
  bucket_id = 'gomezmart-privado'
  and public.gm_owns_private_folder(name)
);

drop policy if exists "gm_private_update" on storage.objects;
create policy "gm_private_update"
on storage.objects for update
to authenticated
using (bucket_id = 'gomezmart-privado' and public.gm_owns_private_folder(name))
with check (bucket_id = 'gomezmart-privado' and public.gm_owns_private_folder(name));

drop policy if exists "gm_private_delete" on storage.objects;
create policy "gm_private_delete"
on storage.objects for delete
to authenticated
using (
  bucket_id = 'gomezmart-privado'
  and (public.gm_owns_private_folder(name) or public.gm_is_temp_media_recipient(name))
);

commit;

-- Comprobar después:
--   select policyname, cmd, roles from pg_policies
--   where schemaname = 'storage' and tablename = 'objects' order by policyname;
--   select id, public from storage.buckets;
