-- =====================================================================================
-- Políticas de Supabase Storage para el bucket `gomezmart-imagenes-usuarios`
-- (GoMezMart · Nexur). NO aplicadas: revisar y ejecutar a mano en el editor SQL de Supabase.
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
--   4. Colaboradores: desplegar onCollaboratorWrittenSyncStores y adminBackfillCollaboratorStores
--      (functions/collaboratorClaims.js) y correr el backfill una vez desde el panel (dryRun primero).
--      Ponen en el token del colaborador el claim `stores` con los uid de los dueños donde trabaja
--      (solo con email verificado y colaboración no revocada). Sin eso, solo los dueños suben fotos.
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

-- Colaboradores (ver nota al final): el token trae el claim `stores` con los uid
-- de los negocios donde colabora; puede escribir en las carpetas de negocio de ese dueño.
create or replace function public.gm_collaborates_in_folder(object_name text)
returns boolean
language sql stable
as $$
  select public.gm_is_firebase_user()
     and (storage.foldername(object_name))[1] = any (array[
           'logos', 'covers', 'sections', 'header_bg', 'desc_bg', 'misc', 'users'
         ])
     and coalesce(auth.jwt() -> 'stores', '[]'::jsonb) ? (storage.foldername(object_name))[2]
     -- dentro de users/{dueño}/ solo productos y habitaciones
     and ((storage.foldername(object_name))[1] <> 'users'
          or (storage.foldername(object_name))[3] = any (array['products', 'hotel_rooms']));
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
-- Colaboradores
-- Un colaborador sube a la carpeta del DUEÑO (SyncManager.getEffectiveUserId devuelve
-- collaborator_owner_id). gm_collaborates_in_folder lo permite con el claim `stores` que mantiene
-- onCollaboratorWrittenSyncStores (trigger sobre users/{dueño}/collaborators/{email}); conserva
-- `role: 'authenticated'` y los demás claims.
-- Al revocar, el claim se quita al instante, pero el token ya emitido sigue valiendo hasta
-- 1 hora (vida del ID token). Si eso no basta: tabla `store_collaborators` en Supabase escrita por
-- la función con la service key y consultada aquí en lugar del claim.
-- =====================================================================================
