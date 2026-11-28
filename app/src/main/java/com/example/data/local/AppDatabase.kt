package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.ActivityDao
import com.example.data.local.dao.AssistantMessageDao
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.GoalDao
import com.example.data.local.dao.HabitDao
import com.example.data.local.dao.HabitLogDao
import com.example.data.local.dao.ReminderDao
import com.example.data.local.dao.RoutineDao
import com.example.data.local.dao.RoutineStepDao
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.HabitLogEntity
import com.example.data.local.entity.ReminderEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.local.entity.RoutineStepEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [
        CategoryEntity::class,
        GoalEntity::class,
        HabitEntity::class,
        HabitLogEntity::class,
        ActivityTaskEntity::class,
        RoutineEntity::class,
        RoutineStepEntity::class,
        ReminderEntity::class,
        AssistantMessageEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun goalDao(): GoalDao
    abstract fun habitDao(): HabitDao
    abstract fun habitLogDao(): HabitLogDao
    abstract fun activityDao(): ActivityDao
    abstract fun routineDao(): RoutineDao
    abstract fun routineStepDao(): RoutineStepDao
    abstract fun reminderDao(): ReminderDao
    abstract fun assistantMessageDao(): AssistantMessageDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val defaultCategories = listOf(
            CategoryEntity(name = "کار و شغل", colorHex = 0xFF7B74F2, iconKey = "work", isDefault = true),
            CategoryEntity(name = "سلامت و ورزش", colorHex = 0xFF49C78A, iconKey = "fitness", isDefault = true),
            CategoryEntity(name = "آموزش و مطالعه", colorHex = 0xFFD067C9, iconKey = "school", isDefault = true),
            CategoryEntity(name = "شخصی", colorHex = 0xFF48A9FE, iconKey = "person", isDefault = true),
            CategoryEntity(name = "مالی", colorHex = 0xFFE89138, iconKey = "wallet", isDefault = true),
            CategoryEntity(name = "خانواده و خانه", colorHex = 0xFFE86A92, iconKey = "home", isDefault = true)
        )

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context.applicationContext).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(context: Context): AppDatabase {
            return Room.databaseBuilder(
                context,
                AppDatabase::class.java,
                "planyar_local.db"
            )
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        CoroutineScope(Dispatchers.IO).launch {
                            INSTANCE?.categoryDao()?.insertAll(defaultCategories)
                        }
                    }
                })
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}
