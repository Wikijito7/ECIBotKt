package es.wokis.commands.radio

import es.wokis.message.ComponentId

/** True when [id] is a jump-to-last button on any radio page set. */
internal fun isLastButton(id: ComponentId): Boolean = RadioPageSet.forLast(id) != null

/** True when [id] is a go-to-page button on any radio page set. */
internal fun isGotoButton(id: ComponentId): Boolean = RadioPageSet.forGoto(id) != null
