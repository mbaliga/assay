package dev.assay.ai

/** Placeholder replaced by the real CI-only fake in this work package. */
class FakeProvider : ModelProvider {
    override val provenance = AiProvenance(ProvenanceKind.FAKE, "fake", "assay-fake-1")

    override fun complete(system: String, user: String, params: CompletionParams): Completion =
        throw AiException("fake provider is not implemented yet", AiException.Kind.NOT_CONFIGURED)
}
