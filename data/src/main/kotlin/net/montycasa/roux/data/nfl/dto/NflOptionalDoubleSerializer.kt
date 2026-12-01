package net.montycasa.roux.data.nfl.dto

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/**
 * The feed's numeric `value`, or null when the feed states something that is not a number.
 *
 * ESPN writes `"-"` in this field on rows where it still publishes a `displayValue` (the captured summaries do this for
 * `totalYards` and `turnovers`). A plain `Double?` would make the whole summary fail to decode; a zero would turn "not
 * stated" into a comparison the feed never made.
 */
internal object NflOptionalDoubleSerializer : KSerializer<Double?> {
    private val delegate = Double.serializer().nullable

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): Double? {
        val element = (decoder as JsonDecoder).decodeJsonElement()
        return (element as? JsonPrimitive)?.content?.toDoubleOrNull()
    }

    override fun serialize(
        encoder: Encoder,
        value: Double?,
    ) = encoder.encodeSerializableValue(delegate, value)
}
