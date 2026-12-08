package com.gomezmart.app.data;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

@Database(entities = {CalculationEntity.class, ProductEntity.class, SaleEntity.class, DebtorEntity.class, DebtDetailEntity.class, ExpenseEntity.class, ExpenseCategoryEntity.class, ProviderEntity.class, CustomerEntity.class, CashSessionEntity.class, PriceHistoryEntity.class, MovementLogEntity.class, BusinessDebtEntity.class, CommitmentEntity.class, HotelRoomEntity.class, HotelRoomTypeEntity.class, HotelBookingEntity.class, HotelClientEntity.class, HotelRoomLayoutEntity.class, HotelChargeEntity.class, HotelPaymentEntity.class, HotelMaintenanceEntity.class, HotelToolEntity.class, HotelExtraProductEntity.class, LoanClientEntity.class, LoanEntity.class, LoanInstallmentEntity.class, LoanExpenseEntity.class, LoanPaymentEntity.class, LoanBudgetEntity.class, LoanFundingSourceEntity.class, AccountEntity.class, DirectoryUserEntity.class}, version = 79, exportSchema = true)
public abstract class AppDatabase extends RoomDatabase {
    public abstract CalculationDao calculationDao();
    public abstract ProductDao productDao();
    public abstract SaleDao saleDao();
    public abstract DebtorDao debtorDao();
    public abstract ExpenseDao expenseDao();
    public abstract ExpenseCategoryDao expenseCategoryDao();
    public abstract ProviderDao providerDao();
    public abstract CustomerDao customerDao();
    public abstract CashDao cashDao();
    public abstract PriceHistoryDao priceHistoryDao();
    public abstract MovementLogDao movementLogDao();
    public abstract BusinessDebtDao businessDebtDao();
    public abstract CommitmentDao commitmentDao();
    public abstract HotelDao hotelDao();
    public abstract HotelToolDao hotelToolDao();
    public abstract LoanDao loanDao();
    public abstract AccountDao accountDao();
    public abstract SystemMaintenanceDao systemMaintenanceDao();
    public abstract DirectoryUserDao directoryUserDao();

    private static volatile AppDatabase INSTANCE;

    public static final Migration MIGRATION_48_49 = new Migration(48, 49) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE loans ADD COLUMN isPersonal INTEGER NOT NULL DEFAULT 0");
            } catch (Exception e) {
                // Si la columna ya existe por alguna razón, ignorar
            }
        }
    };

    public static final Migration MIGRATION_49_50 = new Migration(49, 50) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE loans ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0");
            } catch (Exception e) {
                // Si la columna ya existe por alguna razón, ignorar
            }
        }
    };

    public static final Migration MIGRATION_50_51 = new Migration(50, 51) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE loan_payments ADD COLUMN receiptPhotoPath TEXT");
            } catch (Exception e) {
                // Si la columna ya existe por alguna razón, ignorar
            }
        }
    };

    public static final Migration MIGRATION_51_52 = new Migration(51, 52) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE movement_logs ADD COLUMN referenceId TEXT");
            } catch (Exception e) {
                // Si la columna ya existe por alguna razón, ignorar
            }
        }
    };

    public static final Migration MIGRATION_52_53 = new Migration(52, 53) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE movement_logs ADD COLUMN isDeleted INTEGER NOT NULL DEFAULT 0");
            } catch (Exception e) {
                // Si la columna ya existe por alguna razón, ignorar
            }
        }
    };

    public static final Migration MIGRATION_53_54 = new Migration(53, 54) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("CREATE TABLE IF NOT EXISTS `loan_funding_sources` (`loanId` TEXT NOT NULL, `isPersonal` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`loanId`))");
            } catch (Exception e) {
                // Si la tabla ya existe por alguna razón, ignorar
            }
        }
    };

    public static final Migration MIGRATION_54_55 = new Migration(54, 55) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("CREATE TABLE IF NOT EXISTS `accounts` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `bankName` TEXT NOT NULL, `accountNumber` TEXT NOT NULL, `balance` REAL NOT NULL, `accountType` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `isSynced` INTEGER NOT NULL, `isDeleted` INTEGER NOT NULL, PRIMARY KEY(`id`))");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_55_56 = new Migration(55, 56) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE loan_expenses ADD COLUMN accountId TEXT NOT NULL DEFAULT ''");
                database.execSQL("ALTER TABLE loan_expenses ADD COLUMN accountName TEXT NOT NULL DEFAULT ''");
                database.execSQL("ALTER TABLE loan_payments ADD COLUMN accountId TEXT NOT NULL DEFAULT ''");
                database.execSQL("ALTER TABLE loan_payments ADD COLUMN accountName TEXT NOT NULL DEFAULT ''");
                database.execSQL("ALTER TABLE loan_budgets ADD COLUMN includedAccountIds TEXT NOT NULL DEFAULT ''");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_56_57 = new Migration(56, 57) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE accounts ADD COLUMN origin TEXT NOT NULL DEFAULT 'BUSINESS'");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_57_58 = new Migration(57, 58) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE loan_expenses ADD COLUMN tipoCuenta TEXT NOT NULL DEFAULT ''");
                database.execSQL("ALTER TABLE loan_payments ADD COLUMN montoAbonado REAL NOT NULL DEFAULT 0.0");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_58_59 = new Migration(58, 59) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("CREATE INDEX IF NOT EXISTS index_products_isDeleted_nombre ON products(isDeleted, nombre)");
                database.execSQL("CREATE INDEX IF NOT EXISTS index_products_isDeleted_categoria_nombre ON products(isDeleted, categoria, nombre)");
                database.execSQL("CREATE INDEX IF NOT EXISTS index_products_isDeleted_codigo ON products(isDeleted, codigo)");
                database.execSQL("CREATE INDEX IF NOT EXISTS index_products_isSynced_isDeleted ON products(isSynced, isDeleted)");

                database.execSQL("CREATE INDEX IF NOT EXISTS index_sales_isDeleted_timestamp ON sales(isDeleted, timestamp)");
                database.execSQL("CREATE INDEX IF NOT EXISTS index_sales_isDeleted_categoria ON sales(isDeleted, categoria)");
                database.execSQL("CREATE INDEX IF NOT EXISTS index_sales_productId ON sales(productId)");
                database.execSQL("CREATE INDEX IF NOT EXISTS index_sales_transactionId ON sales(transactionId)");
                database.execSQL("CREATE INDEX IF NOT EXISTS index_sales_isSynced_isDeleted ON sales(isSynced, isDeleted)");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_59_60 = new Migration(59, 60) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                // Sincronizar índices
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_60_61 = new Migration(60, 61) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                // Sincronizar migración 60 -> 61
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_61_62 = new Migration(61, 62) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("CREATE TABLE IF NOT EXISTS `hotel_clients` (" +
                        "`id` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`doc` TEXT NOT NULL, " +
                        "`nationality` TEXT NOT NULL, " +
                        "`phone` TEXT NOT NULL, " +
                        "`origin` TEXT NOT NULL, " +
                        "`notes` TEXT NOT NULL, " +
                        "`totalVisits` INTEGER NOT NULL, " +
                        "`lastVisitTimestamp` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "`isSynced` INTEGER NOT NULL, " +
                        "`isDeleted` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_62_63 = new Migration(62, 63) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("ALTER TABLE `hotel_clients` ADD COLUMN `clientTag` TEXT NOT NULL DEFAULT 'NORMAL'");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_63_64 = new Migration(63, 64) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("CREATE TABLE IF NOT EXISTS `local_chats` (" +
                        "`ownerUid` TEXT NOT NULL, " +
                        "`chatId` TEXT NOT NULL, " +
                        "`otherUid` TEXT NOT NULL, " +
                        "`otherName` TEXT NOT NULL, " +
                        "`otherPhotoUrl` TEXT NOT NULL, " +
                        "`otherTitle` TEXT NOT NULL, " +
                        "`otherBizLogoUrl` TEXT NOT NULL, " +
                        "`otherEmail` TEXT NOT NULL, " +
                        "`otherPhone` TEXT NOT NULL, " +
                        "`lastMessageText` TEXT NOT NULL, " +
                        "`lastMessageType` TEXT NOT NULL, " +
                        "`lastMessageSenderId` TEXT NOT NULL, " +
                        "`lastMessageStatus` TEXT NOT NULL, " +
                        "`lastMessageTime` INTEGER NOT NULL, " +
                        "`unreadCount` INTEGER NOT NULL, " +
                        "`isPinned` INTEGER NOT NULL, " +
                        "`isMuted` INTEGER NOT NULL, " +
                        "`isDeletedLocally` INTEGER NOT NULL, " +
                        "`clearedUntil` INTEGER NOT NULL, " +
                        "`requestStatus` TEXT NOT NULL, " +
                        "`requestedBy` TEXT NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`ownerUid`, `chatId`))");

                database.execSQL("CREATE TABLE IF NOT EXISTS `local_chat_messages` (" +
                        "`ownerUid` TEXT NOT NULL, " +
                        "`id` TEXT NOT NULL, " +
                        "`chatId` TEXT NOT NULL, " +
                        "`senderId` TEXT NOT NULL, " +
                        "`messageText` TEXT NOT NULL, " +
                        "`messageType` TEXT NOT NULL, " +
                        "`localMediaPath` TEXT, " +
                        "`remoteMediaTempUrl` TEXT, " +
                        "`remoteMediaStoragePath` TEXT, " +
                        "`productId` TEXT NOT NULL, " +
                        "`productPhoto` TEXT NOT NULL, " +
                        "`productPrice` REAL NOT NULL, " +
                        "`productCategory` TEXT NOT NULL, " +
                        "`productStoreId` TEXT NOT NULL, " +
                        "`productStoreName` TEXT NOT NULL, " +
                        "`productStoreType` TEXT NOT NULL, " +
                        "`linkedOrderId` TEXT NOT NULL, " +
                        "`deliveryLat` REAL NOT NULL, " +
                        "`deliveryLng` REAL NOT NULL, " +
                        "`deliveryAddress` TEXT NOT NULL, " +
                        "`deliveryStatus` TEXT NOT NULL, " +
                        "`timestamp` INTEGER NOT NULL, " +
                        "`isDeletedLocally` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`ownerUid`, `id`))");

                database.execSQL("CREATE INDEX IF NOT EXISTS `index_local_chat_messages_ownerUid_chatId_timestamp` ON `local_chat_messages` (`ownerUid`, `chatId`, `timestamp`)");
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_local_chat_messages_ownerUid_chatId_isDeletedLocally` ON `local_chat_messages` (`ownerUid`, `chatId`, `isDeletedLocally`)");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_64_65 = new Migration(64, 65) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try {
                database.execSQL("CREATE TABLE IF NOT EXISTS `directory_users` (" +
                        "`uid` TEXT NOT NULL, " +
                        "`displayName` TEXT NOT NULL, " +
                        "`nameNormalized` TEXT NOT NULL, " +
                        "`photoUrl` TEXT NOT NULL, " +
                        "`businessTitle` TEXT NOT NULL, " +
                        "`businessLogoUrl` TEXT NOT NULL, " +
                        "`isBusiness` INTEGER NOT NULL, " +
                        "`email` TEXT NOT NULL, " +
                        "`phone` TEXT NOT NULL, " +
                        "`allowDirectorySearch` INTEGER NOT NULL, " +
                        "`shareContactWithFriends` INTEGER NOT NULL, " +
                        "`messagePrivacy` TEXT NOT NULL, " +
                        "`isBanned` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`uid`))");
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_directory_users_nameNormalized` ON `directory_users` (`nameNormalized`)");
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_directory_users_updatedAt` ON `directory_users` (`updatedAt`)");
            } catch (Exception e) {}
        }
    };

    public static final Migration MIGRATION_65_66 = new Migration(65, 66) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `username` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `accountStatus` TEXT NOT NULL DEFAULT 'ACTIVE'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `mergedIntoUid` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `isVerified` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `lastActiveAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("CREATE INDEX IF NOT EXISTS `index_directory_users_username` ON `directory_users` (`username`)"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `otherUsername` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `otherAccountStatus` TEXT NOT NULL DEFAULT 'ACTIVE'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `mergedIntoUid` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
        }
    };

    public static final Migration MIGRATION_66_67 = new Migration(66, 67) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `accountRole` TEXT NOT NULL DEFAULT 'BUYER'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `primaryBusinessType` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `primaryBusinessName` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `primaryBusinessOnline` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `primaryBusinessOwnerUid` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `publishedStoresCount` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
        }
    };

    public static final Migration MIGRATION_67_68 = new Migration(67, 68) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            // Privacidad Zero-PII: purgar cualquier correo o teléfono personal cacheado en el directorio local
            try { database.execSQL("UPDATE `directory_users` SET `email` = '', `phone` = ''"); } catch (Exception ignored) {}
        }
    };

    public static final Migration MIGRATION_68_69 = new Migration(68, 69) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `lastReadByMeAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `lastSyncedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
        }
    };

    public static final Migration MIGRATION_69_70 = new Migration(69, 70) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `planTier` TEXT NOT NULL DEFAULT 'FREE'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `planExpiresAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `directory_users` ADD COLUMN `verificationStatus` TEXT NOT NULL DEFAULT 'NONE'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `otherPlanTier` TEXT NOT NULL DEFAULT 'FREE'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `otherPlanExpiresAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `local_chats` ADD COLUMN `otherIsVerified` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
        }
    };

    public static final Migration MIGRATION_70_71 = new Migration(70, 71) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            // Extensión retrocompatible de `expenses` (Productos + Hotel)
            try { database.execSQL("ALTER TABLE `expenses` ADD COLUMN `accountId` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `expenses` ADD COLUMN `accountName` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `expenses` ADD COLUMN `iconKey` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `expenses` ADD COLUMN `colorHex` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `expenses` ADD COLUMN `receiptPhotoPath` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `expenses` ADD COLUMN `businessSystem` TEXT NOT NULL DEFAULT 'PRODUCTS'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `expenses` ADD COLUMN `recurrenceRule` TEXT NOT NULL DEFAULT 'NONE'"); } catch (Exception ignored) {}

            // Extensión retrocompatible de `loan_expenses` (Préstamos)
            try { database.execSQL("ALTER TABLE `loan_expenses` ADD COLUMN `iconKey` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `loan_expenses` ADD COLUMN `colorHex` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `loan_expenses` ADD COLUMN `receiptPhotoPath` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `loan_expenses` ADD COLUMN `isPaid` INTEGER NOT NULL DEFAULT 1"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `loan_expenses` ADD COLUMN `fechaProgramada` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `loan_expenses` ADD COLUMN `recurrenceRule` TEXT NOT NULL DEFAULT 'NONE'"); } catch (Exception ignored) {}

            // Nueva tabla de categorías personalizables y presupuestos de gastos
            try {
                database.execSQL("CREATE TABLE IF NOT EXISTS `expense_categories` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `iconKey` TEXT NOT NULL, `colorHex` TEXT NOT NULL, `isPersonal` INTEGER NOT NULL, `businessSystem` TEXT NOT NULL, `monthlyBudget` REAL NOT NULL, `sortOrder` INTEGER NOT NULL, `isCustom` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `isSynced` INTEGER NOT NULL, `isDeleted` INTEGER NOT NULL, PRIMARY KEY(`id`))");
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_categories_businessSystem` ON `expense_categories` (`businessSystem`)");
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_expense_categories_isPersonal` ON `expense_categories` (`isPersonal`)");
            } catch (Exception ignored) {}
        }
    };

    public static final Migration MIGRATION_71_72 = new Migration(71, 72) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            // Extensión retrocompatible de `products`: multi-imagen (1-3 fotos), formato de tarjeta y elegibilidad Mercado
            try { database.execSQL("ALTER TABLE `products` ADD COLUMN `extraPhotoPaths` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `products` ADD COLUMN `extraPhotoUrls` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `products` ADD COLUMN `cardAspectRatio` TEXT NOT NULL DEFAULT '1:1'"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `products` ADD COLUMN `publishToMarketplace` INTEGER NOT NULL DEFAULT 1"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `products` ADD COLUMN `marketplaceEligible` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `products` ADD COLUMN `aiEnhanced` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
        }
    };

    /**
     * 72 → 73: `local_chats` y `local_chat_messages` dejan de pertenecer a esta base
     * (viven en {@link ChatDatabase}). Las tablas físicas NO se borran aquí: las copia y
     * elimina {@link ChatDatabaseMigrator} para no perder chats que aún no se migraron.
     */
    public static final Migration MIGRATION_72_73 = new Migration(72, 73) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            // Sin cambios estructurales en las tablas que siguen perteneciendo a AppDatabase.
        }
    };

    /**
     * 73 → 74: tipos de habitación (planes) del hospedaje y datos para publicar en el Mercado:
     * tipo y precio propio por habitación, características y fotos 2 y 3.
     */
    public static final Migration MIGRATION_73_74 = new Migration(73, 74) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS `hotel_room_types` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `baseRate` REAL NOT NULL, `updatedAt` INTEGER NOT NULL, `isSynced` INTEGER NOT NULL, `isDeleted` INTEGER NOT NULL, PRIMARY KEY(`id`))");
            database.execSQL("CREATE INDEX IF NOT EXISTS `index_hotel_room_types_isDeleted` ON `hotel_room_types` (`isDeleted`)");
            try { database.execSQL("ALTER TABLE `hotel_rooms` ADD COLUMN `roomTypeId` TEXT"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_rooms` ADD COLUMN `hasCustomRate` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_rooms` ADD COLUMN `amenities` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_rooms` ADD COLUMN `extraPhotoPaths` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_rooms` ADD COLUMN `extraPhotoUrls` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
        }
    };

    public static final Migration MIGRATION_74_75 = new Migration(74, 75) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            // Registro de huéspedes: sexo, edad y fecha de nacimiento leídos del DNI
            try { database.execSQL("ALTER TABLE `hotel_bookings` ADD COLUMN `guestSex` TEXT"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_bookings` ADD COLUMN `guestAge` INTEGER"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_bookings` ADD COLUMN `guestBirthDate` TEXT"); } catch (Exception ignored) {}
        }
    };

    /**
     * 75 → 76: productos adicionales del hotel (minibar/tienda con inventario, código QR y foto)
     * y metadatos de producto/foto en los consumos cargados a habitaciones (`hotel_charges`).
     */
    public static final Migration MIGRATION_75_76 = new Migration(75, 76) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS `hotel_extra_products` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `price` REAL NOT NULL, `stock` INTEGER NOT NULL, `trackStock` INTEGER NOT NULL, `barcode` TEXT NOT NULL, `photoPath` TEXT NOT NULL, `photoUrl` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `isSynced` INTEGER NOT NULL, `isDeleted` INTEGER NOT NULL, PRIMARY KEY(`id`))");
            try { database.execSQL("ALTER TABLE `hotel_charges` ADD COLUMN `productId` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_charges` ADD COLUMN `quantity` INTEGER NOT NULL DEFAULT 1"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_charges` ADD COLUMN `unitPrice` REAL NOT NULL DEFAULT 0.0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_charges` ADD COLUMN `photoPath` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_charges` ADD COLUMN `photoUrl` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
        }
    };

    /**
     * 76 → 77: añade `updatedAt` real a todas las entidades del módulo Hotel que no lo tenían
     * para resolver conflictos dueño ↔ recepción sin depender de `lastCleaned` ni pisar ediciones
     * concurrentes al marcar `isSynced = 1`.
     */
    public static final Migration MIGRATION_76_77 = new Migration(76, 77) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try { database.execSQL("ALTER TABLE `hotel_rooms` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("UPDATE `hotel_rooms` SET `updatedAt` = `lastCleaned` WHERE `updatedAt` = 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_bookings` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("UPDATE `hotel_bookings` SET `updatedAt` = `timestamp` WHERE `updatedAt` = 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_charges` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("UPDATE `hotel_charges` SET `updatedAt` = `timestamp` WHERE `updatedAt` = 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_payments` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("UPDATE `hotel_payments` SET `updatedAt` = `timestamp` WHERE `updatedAt` = 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_maintenance` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("UPDATE `hotel_maintenance` SET `updatedAt` = `timestamp` WHERE `updatedAt` = 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_room_layouts` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `hotel_tools` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
            try { database.execSQL("UPDATE `hotel_tools` SET `updatedAt` = `registrationDate` WHERE `updatedAt` = 0"); } catch (Exception ignored) {}
        }
    };

    /** Tipo de producto (prenda, zapatillas, electrónico) y sus detalles. Vacío = producto genérico. */
    public static final Migration MIGRATION_77_78 = new Migration(77, 78) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            try { database.execSQL("ALTER TABLE `products` ADD COLUMN `productType` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            try { database.execSQL("ALTER TABLE `products` ADD COLUMN `productAttributes` TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
        }
    };

    /** Control de caja completo: movimientos manuales, conteo por denominación y totales del cierre. */
    public static final Migration MIGRATION_78_79 = new Migration(78, 79) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            String[] columns = {
                    "`movementsJson` TEXT NOT NULL DEFAULT ''",
                    "`countJson` TEXT NOT NULL DEFAULT ''",
                    "`expectedCash` REAL",
                    "`cashSales` REAL NOT NULL DEFAULT 0",
                    "`digitalSales` REAL NOT NULL DEFAULT 0",
                    "`cardSales` REAL NOT NULL DEFAULT 0",
                    "`cashIn` REAL NOT NULL DEFAULT 0",
                    "`cashOut` REAL NOT NULL DEFAULT 0",
                    "`ticketCount` INTEGER NOT NULL DEFAULT 0",
                    "`nextFloat` REAL",
                    "`openedBy` TEXT NOT NULL DEFAULT ''",
                    "`closedBy` TEXT NOT NULL DEFAULT ''",
                    "`updatedAt` INTEGER NOT NULL DEFAULT 0"
            };
            for (String column : columns) {
                try { database.execSQL("ALTER TABLE `cash_sessions` ADD COLUMN " + column); } catch (Exception ignored) {}
            }
        }
    };

    public static final String DB_NAME = "asistente_comercial_db";
    public static final int DB_VERSION = 79;
    /** Primera versión con migraciones explícitas; desde las anteriores no hay camino posible. */
    private static final int FIRST_MIGRATABLE_VERSION = 48;
    private static final int MAX_BACKUPS = 2;
    private static final String TAG = "AppDatabase";

    /** Todas las migraciones, en orden. Las usa también el test de cadena de migraciones. */
    public static final Migration[] ALL_MIGRATIONS = {
            MIGRATION_48_49, MIGRATION_49_50, MIGRATION_50_51, MIGRATION_51_52, MIGRATION_52_53,
            MIGRATION_53_54, MIGRATION_54_55, MIGRATION_55_56, MIGRATION_56_57, MIGRATION_57_58,
            MIGRATION_58_59, MIGRATION_59_60, MIGRATION_60_61, MIGRATION_61_62, MIGRATION_62_63,
            MIGRATION_63_64, MIGRATION_64_65, MIGRATION_65_66, MIGRATION_66_67, MIGRATION_67_68,
            MIGRATION_68_69, MIGRATION_69_70, MIGRATION_70_71, MIGRATION_71_72, MIGRATION_72_73,
            MIGRATION_73_74, MIGRATION_74_75, MIGRATION_75_76, MIGRATION_76_77, MIGRATION_77_78,
            MIGRATION_78_79
    };

    private static final java.util.concurrent.atomic.AtomicReference<Context> context_holder =
            new java.util.concurrent.atomic.AtomicReference<>();

    /**
     * Deja constancia de que la base local tuvo que recrearse. Solo puede ocurrir al
     * actualizar desde una versión anterior a la 48 o al instalar una versión más antigua
     * (downgrade). Antes se usaba `onCreate`, que también se dispara en instalaciones nuevas.
     */
    private static final RoomDatabase.Callback DB_CALLBACK = new RoomDatabase.Callback() {
        @Override
        public void onDestructiveMigration(@NonNull SupportSQLiteDatabase db) {
            super.onDestructiveMigration(db);
            try {
                Context ctx = context_holder.get();
                if (ctx != null) {
                    ctx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                            .edit().putBoolean("db_was_recreated", true).apply();
                }
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                        .log("AppDatabase recreada por migración destructiva");
            } catch (Exception e) {
                android.util.Log.w(TAG, "No se pudo registrar la recreación de la base", e);
            }
        }
    };

    public static AppDatabase getDatabase(final Context context) {
        if (INSTANCE == null) {
            synchronized (AppDatabase.class) {
                if (INSTANCE == null) {
                    Context appContext = context.getApplicationContext();
                    context_holder.set(appContext);
                    backupBeforeUpgradeIfNeeded(appContext);
                    INSTANCE = Room.databaseBuilder(appContext, AppDatabase.class, DB_NAME)
                            .addMigrations(ALL_MIGRATIONS)
                            // Solo se recrea la base si viene de versiones sin migración posible (1–47).
                            // Desde la 48 en adelante una migración faltante es un error de programación
                            // y debe detectarse en los tests, no borrar los datos del usuario.
                            .fallbackToDestructiveMigrationFrom(true, legacyVersionsWithoutMigration())
                            .fallbackToDestructiveMigrationOnDowngrade(true)
                            .addCallback(DB_CALLBACK)
                            .build();
                }
            }
        }
        return INSTANCE;
    }

    static int[] legacyVersionsWithoutMigration() {
        int[] versions = new int[FIRST_MIGRATABLE_VERSION - 1];
        for (int i = 0; i < versions.length; i++) versions[i] = i + 1;
        return versions;
    }

    /**
     * Si la base instalada es de una versión anterior, guarda una copia del archivo en
     * `no_backup/db_backups/` antes de que Room la migre. Así, si una migración falla o la
     * base se recrea, los datos del usuario siguen siendo recuperables.
     */
    private static void backupBeforeUpgradeIfNeeded(Context appContext) {
        java.io.File dbFile = appContext.getDatabasePath(DB_NAME);
        if (!dbFile.exists()) return;
        int installedVersion;
        try (android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase.openDatabase(
                dbFile.getPath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)) {
            installedVersion = db.getVersion();
        } catch (Exception e) {
            android.util.Log.w(TAG, "No se pudo leer la versión de la base instalada", e);
            return;
        }
        if (installedVersion <= 0 || installedVersion >= DB_VERSION) return;

        java.io.File backupDir = new java.io.File(appContext.getNoBackupFilesDir(), "db_backups");
        if (!backupDir.exists() && !backupDir.mkdirs()) return;
        String prefix = DB_NAME + ".v" + installedVersion;
        try {
            for (String suffix : new String[]{"", "-wal", "-shm"}) {
                java.io.File source = new java.io.File(dbFile.getPath() + suffix);
                if (source.exists()) {
                    copyFile(source, new java.io.File(backupDir, prefix + suffix + ".bak"));
                }
            }
            pruneOldBackups(backupDir);
        } catch (Exception e) {
            android.util.Log.w(TAG, "No se pudo respaldar la base antes de migrar", e);
            try {
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
            } catch (Exception ignored) {
                // Crashlytics puede no estar inicializado (por ejemplo, en tests).
            }
        }
    }

    private static void copyFile(java.io.File source, java.io.File target) throws java.io.IOException {
        try (java.io.InputStream in = new java.io.FileInputStream(source);
             java.io.OutputStream out = new java.io.FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
    }

    /** Conserva solo los respaldos de las {@link #MAX_BACKUPS} versiones más recientes. */
    private static void pruneOldBackups(java.io.File backupDir) {
        java.io.File[] mains = backupDir.listFiles((dir, name) ->
                name.startsWith(DB_NAME + ".v") && name.endsWith(".bak")
                        && !name.contains("-wal") && !name.contains("-shm"));
        if (mains == null || mains.length <= MAX_BACKUPS) return;
        java.util.Arrays.sort(mains, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = MAX_BACKUPS; i < mains.length; i++) {
            String base = mains[i].getName().substring(0, mains[i].getName().length() - ".bak".length());
            for (String suffix : new String[]{"", "-wal", "-shm"}) {
                //noinspection ResultOfMethodCallIgnored
                new java.io.File(backupDir, base + suffix + ".bak").delete();
            }
        }
    }
}
