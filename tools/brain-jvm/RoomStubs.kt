// Пустые заглушки аннотаций Room: чтобы файлы с @Entity и @Dao собирались
// без Android (проверка check.py). Room по ним здесь ничего не генерирует.
// Набор — только то, что используют файлы из must-compile.txt; понадобится
// другая аннотация — добавь сюда, с теми же параметрами, что у настоящей.
package androidx.room
import kotlin.reflect.KClass
annotation class Entity(val tableName: String = "", val indices: Array<Index> = [], val primaryKeys: Array<String> = [], val inheritSuperIndices: Boolean = false, val ignoredColumns: Array<String> = [])
annotation class Index(vararg val value: String, val name: String = "", val unique: Boolean = false)
annotation class Dao
annotation class Insert(val onConflict: Int = 1, val entity: KClass<*> = Any::class)
annotation class Update(val onConflict: Int = 1, val entity: KClass<*> = Any::class)
annotation class Delete
annotation class Query(val value: String)
annotation class Transaction
annotation class PrimaryKey(val autoGenerate: Boolean = false)
annotation class ColumnInfo(val name: String = "", val defaultValue: String = "", val typeAffinity: Int = 1)
object OnConflictStrategy { const val NONE=0; const val REPLACE=1; const val ROLLBACK=2; const val ABORT=3; const val FAIL=4; const val IGNORE=5 }
