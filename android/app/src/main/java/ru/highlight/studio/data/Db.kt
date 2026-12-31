package ru.highlight.studio.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

enum class AnalysisStatus { NONE, QUEUED, RUNNING, DONE, ERROR, CANCELLED }

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val sourceUri: String,
    /** true — файл скопирован/скачан приложением и принадлежит ему. */
    val ownsSource: Boolean,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val fps: Int = 0,
    val hasAudio: Boolean,
    val sizeBytes: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val channelName: String = "",
    val vodId: String = "",
    val vodTitle: String = "",
    val vodUrl: String = "",
    val rightsConfirmed: Boolean = false,
    val analysisStatus: String = AnalysisStatus.NONE.name,
    val analysisStage: String = "",
    val analysisProgress: Float = 0f,
    val analysisError: String = "",
    val analysisNote: String = "",
    val searchStyle: String = "MIXED",
    val clipSeconds: Int = 30,
    val language: String = "ru",
    val useServer: Boolean = false,
    val chatImported: Boolean = false,
)

@Entity(
    tableName = "clips",
    foreignKeys = [ForeignKey(entity = ProjectEntity::class, parentColumns = ["id"], childColumns = ["projectId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("projectId")],
)
data class ClipEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: Long,
    val startMs: Long,
    val endMs: Long,
    val title: String,
    val reason: String = "",
    val score: Float = 0f,
    val manual: Boolean = false,
    val selected: Boolean = false,
    val settingsJson: String = "",
)

@Entity(tableName = "render_jobs", indices = [Index("status")])
data class RenderJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: Long,
    val clipId: Long,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    /** Снимок настроек на момент постановки в очередь. */
    val settingsJson: String,
    val status: String = "QUEUED",
    val stage: String = "",
    val progress: Float = 0f,
    val error: String = "",
    val outputUri: String = "",
    val srtUri: String = "",
    val coverUri: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "presets", indices = [Index(value = ["name"], unique = true)])
data class PresetEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val styleJson: String)

@Dao
interface AppDao {
    @Query("SELECT * FROM projects ORDER BY createdAt DESC") fun projects(): Flow<List<ProjectEntity>>
    @Query("SELECT * FROM projects WHERE id = :id") fun projectFlow(id: Long): Flow<ProjectEntity?>
    @Query("SELECT * FROM projects WHERE id = :id") suspend fun project(id: Long): ProjectEntity?
    @Query("SELECT * FROM projects") suspend fun allProjects(): List<ProjectEntity>
    @Insert suspend fun insertProject(p: ProjectEntity): Long
    @Update suspend fun updateProject(p: ProjectEntity)
    @Query("UPDATE projects SET analysisStatus=:status, analysisStage=:stage, analysisProgress=:progress, analysisError=:error WHERE id=:id")
    suspend fun setAnalysis(id: Long, status: String, stage: String, progress: Float, error: String = "")
    /** Прогресс не перезаписывает отмену, сделанную пользователем. */
    @Query("UPDATE projects SET analysisStatus='RUNNING', analysisStage=:stage, analysisProgress=:progress, analysisError='' WHERE id=:id AND analysisStatus!='CANCELLED'")
    suspend fun setRunning(id: Long, stage: String, progress: Float)
    @Query("DELETE FROM projects WHERE id = :id") suspend fun deleteProject(id: Long)

    @Query("SELECT * FROM clips WHERE projectId = :pid ORDER BY manual DESC, score DESC, startMs") fun clips(pid: Long): Flow<List<ClipEntity>>
    @Query("SELECT * FROM clips WHERE projectId = :pid") suspend fun clipList(pid: Long): List<ClipEntity>
    @Query("SELECT * FROM clips WHERE id = :id") suspend fun clip(id: Long): ClipEntity?
    @Insert suspend fun insertClip(c: ClipEntity): Long
    @Update suspend fun updateClip(c: ClipEntity)
    @Query("DELETE FROM clips WHERE id = :id") suspend fun deleteClip(id: Long)
    @Query("DELETE FROM clips WHERE projectId = :pid AND manual = 0") suspend fun deleteAutoClips(pid: Long)

    @Query("SELECT * FROM render_jobs ORDER BY createdAt DESC") fun jobs(): Flow<List<RenderJobEntity>>
    @Query("SELECT * FROM render_jobs") suspend fun jobList(): List<RenderJobEntity>
    @Query("SELECT * FROM render_jobs WHERE id = :id") suspend fun job(id: Long): RenderJobEntity?
    @Insert suspend fun insertJob(j: RenderJobEntity): Long
    @Update suspend fun updateJob(j: RenderJobEntity)
    @Query("UPDATE render_jobs SET status=:status, stage=:stage, progress=:progress, error=:error WHERE id=:id")
    suspend fun setJob(id: Long, status: String, stage: String, progress: Float, error: String = "")
    @Query("DELETE FROM render_jobs WHERE id = :id") suspend fun deleteJob(id: Long)

    @Query("SELECT * FROM presets ORDER BY name") fun presets(): Flow<List<PresetEntity>>
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE) suspend fun savePreset(p: PresetEntity): Long
    @Query("DELETE FROM presets WHERE id = :id") suspend fun deletePreset(id: Long)
}

@Database(entities = [ProjectEntity::class, ClipEntity::class, RenderJobEntity::class, PresetEntity::class], version = 1, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun dao(): AppDao

    companion object {
        @Volatile private var instance: AppDb? = null
        fun get(context: Context): AppDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AppDb::class.java, "highlight.db").build().also { instance = it }
        }
    }
}

val Context.dao: AppDao get() = AppDb.get(this).dao()
