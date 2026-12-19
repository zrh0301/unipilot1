package cn.unipilot.app;

import androidx.room.*;

@Database(
    entities = {LocalDatabase.Row.class},
    version = 1,
    exportSchema = false)
public abstract class LocalDatabase extends RoomDatabase {
  public abstract Store store();

  @Entity(tableName = "project_state")
  public static class Row {
    @PrimaryKey public int id = 1;
    public long revision;
    public byte[] payload;

    public Row(long revision, byte[] payload) {
      this.revision = revision;
      this.payload = payload;
    }
  }

  @Dao
  public interface Store {
    @Query("SELECT * FROM project_state WHERE id=1")
    Row load();

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long initialize(Row row);

    @Query(
        "UPDATE project_state SET revision=:revision, payload=:payload WHERE id=1 AND"
            + " revision=:expected")
    int save(long expected, long revision, byte[] payload);
  }
}
