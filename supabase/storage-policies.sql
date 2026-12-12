-- =====================================================================================
-- Políticas de Supabase Storage para el bucket `gomezmart-imagenes-usuarios`
-- (GoMezMart · Nexur). NO aplicadas: revisar y ejecutar a mano en el editor SQL de Supabase.
-- 12 dic 2026: la versión lista para ejecutar (con bucket privado y vuelta atrás) está en
-- supabase/migrations/20261212_storage_seguro.sql. Este archivo queda como referencia.
--
-- Requisitos ANTES de aplicarlas (si no, todas las subidas fallan):
--   1. Supabase → Authentication → Sign In / Providers → Third-party Auth → Add provider →
--      Firebase Auth, Project ID: naxor-9d571.
--   2. Desplegar la Cloud Function `ensureSupabaseRoleClaim` (añade el claim
--      role = 'authenticated' a cada cuenta no anónima) y publicar la versión de la app que
--      manda el ID token de Firebase (SupabaseManager.accessToken).
--   3. Las versiones anteriores de la app suben con la clave anon: en cuanto se apliquen estas
--      políticas, sus subidas (fotos de productos, logos, chats, respaldos) dejarán de funcionar.
--      Aplicar cuando la versión mínima en el panel sea 86 (1.5.73) o mayor.
--   4. Colaboradores (equipo por cuenta, functions/teamAccess.js): la función onTeamMembershipWritten
--      pone en el token del miembro el claim `stores` con los uid de los dueños donde es miembro
--      ACTIVO con permiso de catálogo/habitaciones (`products.catalog` o `hotel.rooms.edit`), y lo
--      quita (+ revoca refresh tokens) al suspenderlo o quitarlo. Sin eso, solo los dueños suben fotos.
--
-- Esquema de rutas: el SEGUNDO segmento es siempre el uid del dueño de la carpeta
--   profiles/{uid}/..., logos/{uid}/..., covers/{uid}/..., sections/{uid}/...,
--   header_bg/{uid}/..., desc_bg/{uid}/..., misc/{uid}/..., users/{uid}/products/...,
--   users/{uid}/hotel_rooms/..., chat_backups/{uid}/..., chat_images/{uid}/{chatId}/...,
--   reports/{uid}/errors/..., temp_chat_media/{remitente}/{destinatario}/...
-- Las fotos antiguas siguen en su ruta y se leen por su URL pública (el bucket es público:
-- la lectura por URL pública no pasa por estas políticas). Rutas antiguas sin uid
-- (chat_images/{chatId}/..., reports/errors/{uid}_..., temp_chat_media/{destinatario}/...)
-- solo podrán borrarse con la service key (limpieza desde el servidor).
-- =====================================================================================

-- 0) Quitar las políticas permisivas actuales del bucket (las que dejan INSERT/UPDATE a `anon`
--    o a `public` en todo el bucket). "Leer propias imagenes (upsert)" también se puede quitar:
--    gm_select_own_folder (abajo) la reemplaza (el upsert necesita SELECT sobre el objeto).
--    Listarlas primero:
--      select policyname, cmd, roles, qual, with_check
--      from pg_policies where schemaname = 'storage' and tablename = 'objects';
--    y borrarlas por nombre, p. ej.:
--      drop policy if exists "<nombre de la política permisiva>" on storage.objects;

-- 1) Funciones auxiliares ---------------------------------------------------------------

-- Token emitido por el proyecto de Firebase de la app.
create or replace function public.gm_is_firebase_user()
returns boolean
language sql stable
as $$
  select coalesce(auth.jwt() ->> 'iss', '') = 'https://securetoken.google.com/naxor-9d571'
     and coalesce(auth.jwt() ->> 'sub', '') <> '';
$$;

-- Prefijos permitidos (primer segmento de la ruta).
create or replace function public.gm_allowed_prefix(object_name text)
returns boolean
language sql immutable
as $$
  select (storage.foldername(object_name))[1] = any (array[
    'profiles', 'logos', 'covers', 'sections', 'header_bg', 'desc_bg', 'misc',
    'users', 'chat_backups', 'chat_images', 'reports', 'temp_chat_media', 'stores'
  ]);
$$;

-- La carpeta (segundo segmento) es del usuario del token.
create or replace function public.gm_owns_folder(object_name text)
returns boolean
language sql stable
as $$
  select public.gm_is_firebase_user()
     and public.gm_allowed_prefix(object_name)
     and (storage.foldername(object_name))[2] = auth.jwt() ->> 'sub';
$$;

-- Colaboradores (ver nota al final): el token trae el claim `stores` solo para miembros
-- ACTIVOS con permiso de catálogo (`products.catalog`) o habitaciones (`hotel.rooms.edit`).
-- Seguridad: un colaborador solo puede operar en `users/{dueño}/products/...` y
-- `users/{dueño}/hotel_rooms/...` y `users/{dueño}/hotel_extras/...` (fotos del minibar); nunca en logos, portadas, secciones ni configuración visual
-- de la tienda (exclusivo del dueño según teamCatalog.js).
create or replace function public.gm_collaborates_in_folder(object_name text)
returns boolean
language sql stable
as $$
  select public.gm_is_firebase_user()
     and (storage.foldername(object_name))[1] = 'users'
     and coalesce(auth.jwt() -> 'stores', '[]'::jsonb) ? (storage.foldername(object_name))[2]
     and (storage.foldername(object_name))[3] = any (array['products', 'hotel_rooms', 'hotel_extras']);
$$;

-- 2) Políticas -------------------------------------------------------------------------

-- Leer/listar la propia carpeta (necesario para upsert y para descargar el respaldo de chats
-- con downloadAuthenticated). La lectura pública por URL no depende de esta política.
create policy "gm_select_own_folder"
on storage.objects for select
to authenticated
using (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and (public.gm_owns_folder(name) or public.gm_collaborates_in_folder(name))
);

create policy "gm_insert_own_folder"
on storage.objects for insert
to authenticated
with check (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and (public.gm_owns_folder(name) or public.gm_collaborates_in_folder(name))
);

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

-- Borrar: dueño de la carpeta; en temp_chat_media también el destinatario (tercer segmento),
-- que la borra al descargar la foto.
create policy "gm_delete_own_folder"
on storage.objects for delete
to authenticated
using (
  bucket_id = 'gomezmart-imagenes-usuarios'
  and (
    public.gm_owns_folder(name)
    or public.gm_collaborates_in_folder(name)
    or (
      public.gm_is_firebase_user()
      and (storage.foldername(name))[1] = 'temp_chat_media'
      and (storage.foldername(name))[3] = auth.jwt() ->> 'sub'
    )
  )
);

-- =====================================================================================
-- 3) Bucket PRIVADO recomendado para datos sensibles (`gomezmart-privado`)
--    Migrar `chat_backups`, `chat_images`, `temp_chat_media` y `reports` fuera del bucket
--    público `gomezmart-imagenes-usuarios` para que nunca sean descargables por URL pública
--    sin sesión (servir mediante `createSignedUrl` o `downloadAuthenticated`).
--
--    Crear primero el bucket en Supabase Storage como PRIVATE (`public = false`):
--      insert into storage.buckets (id, name, public)
--      values ('gomezmart-privado', 'gomezmart-privado', false)
--      on conflict (id) do nothing;
--
--    Prefijos permitidos en el bucket privado:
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

--    Políticas RLS para `gomezmart-privado` (aplicar tras crear el bucket privado):
--    create policy "gm_private_select"
--    on storage.objects for select to authenticated
--    using (
--      bucket_id = 'gomezmart-privado'
--      and (
--        public.gm_owns_private_folder(name)
--        or (
--          public.gm_is_firebase_user()
--          and (storage.foldername(name))[1] = 'temp_chat_media'
--          and (storage.foldername(name))[3] = auth.jwt() ->> 'sub'
--        )
--      )
--    );
--
--    create policy "gm_private_insert"
--    on storage.objects for insert to authenticated
--    with check (
--      bucket_id = 'gomezmart-privado'
--      and public.gm_owns_private_folder(name)
--    );
--
--    create policy "gm_private_update"
--    on storage.objects for update to authenticated
--    using (bucket_id = 'gomezmart-privado' and public.gm_owns_private_folder(name))
--    with check (bucket_id = 'gomezmart-privado' and public.gm_owns_private_folder(name));
--
--    create policy "gm_private_delete"
--    on storage.objects for delete to authenticated
--    using (
--      bucket_id = 'gomezmart-privado'
--      and (
--        public.gm_owns_private_folder(name)
--        or (
--          public.gm_is_firebase_user()
--          and (storage.foldername(name))[1] = 'temp_chat_media'
--          and (storage.foldername(name))[3] = auth.jwt() ->> 'sub'
--        )
--      )
--    );
-- =====================================================================================

-- =====================================================================================
-- Colaboradores
-- Un colaborador con permiso `products.catalog` o `hotel.rooms.edit` sube fotos de productos
-- o habitaciones a la carpeta del DUEÑO (`users/{dueño}/products/...` o `hotel_rooms/...`).
-- gm_collaborates_in_folder lo permite con el claim `stores` que mantiene onTeamMembershipWritten
-- (functions/teamAccess.js); conserva `role: 'authenticated'` y los demás claims.
-- Al suspender o quitar al miembro, el claim se quita al instante y se invoca
-- `revokeRefreshTokens(memberUid)` en Firebase Auth. Para revocación inmediata en Supabase
-- sin esperar la caducidad del JWT (hasta 1 hora), usar además una tabla `store_collaborators`
-- sincronizada por el servidor con la service key.
-- =====================================================================================
