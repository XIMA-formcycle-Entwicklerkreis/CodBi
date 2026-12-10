package com.github.xima_formcycle_entwicklerkreis.fc.plugin.codbi.logic.cb

import java.io.Serializable

/**
 * Composite primary key of [CodbiAiSpecialist]: the specialist [name] is unique per [mandantId].
 *
 * `mandantId = 0` denotes a system-wide specialist that every mandant inherits; a positive id is a
 * private specialist of that mandant.
 */
class CodbiAiSpecialistId : Serializable {

  companion object {
    private const val serialVersionUID: Long = 1L
  }

  /** The formcycle mandant/client id this specialist row belongs to (0 = system-wide). */
  var mandantId: Long = 0L

  /** The case-preserving specialist name (unique per [mandantId]). */
  var name: String = ""

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is CodbiAiSpecialistId) return false
    return mandantId == other.mandantId && name == other.name
  }

  override fun hashCode(): Int {
    var result = mandantId.hashCode()
    result = 31 * result + name.hashCode()
    return result
  }
}
