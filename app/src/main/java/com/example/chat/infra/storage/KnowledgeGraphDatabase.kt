package com.example.chat.infra.storage

import androidx.room.TypeConverter

/**
 * Room 类型转换器
 */
class Converters {
    @TypeConverter
    fun fromEntityType(value: EntityType): String = value.name

    @TypeConverter
    fun toEntityType(value: String): EntityType = EntityType.valueOf(value)

    @TypeConverter
    fun fromRelationType(value: RelationType): String = value.name

    @TypeConverter
    fun toRelationType(value: String): RelationType = RelationType.valueOf(value)

    @TypeConverter
    fun fromFactCategory(value: FactCategory): String = value.name

    @TypeConverter
    fun toFactCategory(value: String): FactCategory = FactCategory.valueOf(value)

    // V2 新增类型转换器
    @TypeConverter
    fun fromTagCategory(value: TagCategory): String = value.name

    @TypeConverter
    fun toTagCategory(value: String): TagCategory = TagCategory.valueOf(value)

    @TypeConverter
    fun fromClusterType(value: ClusterType): String = value.name

    @TypeConverter
    fun toClusterType(value: String): ClusterType = ClusterType.valueOf(value)

    @TypeConverter
    fun fromShareType(value: ShareType): String = value.name

    @TypeConverter
    fun toShareType(value: String): ShareType = ShareType.valueOf(value)
}
