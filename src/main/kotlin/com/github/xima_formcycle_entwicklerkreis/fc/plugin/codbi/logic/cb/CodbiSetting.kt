package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import java.io.Serializable
import java.util.Date
import javax.persistence.Column
import javax.persistence.Entity
import javax.persistence.Id
import javax.persistence.IdClass
import javax.persistence.Lob
import javax.persistence.Table

/**
 * A generic per-mandant CodBi setting stored as a key/value pair.
 *
 * The [settingKey] is the original plugin-property name so the precedence stays explicit:
 * a missing row means "inherit the deployment property", a present row (even with an empty
 * value) means "this scope overrides it". Currently used for the list-shaped settings:
 * - `APIDoc_UsersAllowedToSYNC` (system-wide, `mandantId = 0`)
 * - `AI_FormAssistant_ForbiddenElements_NonSyncUsers`
 * - `AI_FormAssistant_ForbiddenElements_<username>`
 *
 * @since 1.4.0
 */
@IdClass(CodbiSettingId::class)
@Entity
@Table(name = "codbi_setting")
class CodbiSetting(
    /** The formcycle mandant/client id this row belongs to. `0` = system-wide. */
    @Id @Column(name = "mandant_id", nullable = false) var mandantId: Long = 0L,
    /** The setting key (the original plugin-property name). */
    @Id @Column(name = "setting_key", nullable = false) var settingKey: String = "",
    /** The stored value; `null` and an empty string both mean "configured empty". */
    @Lob @Column(name = "setting_value") var value: String? = null,
    /** When the setting was last changed. */
    @Column(name = "updated_at") var updatedAt: Date = Date(),
)

/** Composite primary key for [CodbiSetting]. */
class CodbiSettingId : Serializable {

  companion object {
    private const val serialVersionUID: Long = 1L
  }

  /** The formcycle mandant/client id this row belongs to (0 = system-wide). */
  var mandantId: Long = 0L

  /** The setting key (the original plugin-property name). */
  var settingKey: String = ""

  constructor()

  constructor(mandantId: Long, settingKey: String) {
    this.mandantId = mandantId
    this.settingKey = settingKey
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is CodbiSettingId) return false
    return mandantId == other.mandantId && settingKey == other.settingKey
  }

  override fun hashCode(): Int {
    var result = mandantId.hashCode()
    result = 31 * result + settingKey.hashCode()
    return result
  }
}
