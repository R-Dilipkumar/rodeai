package io.github.rdilipkumar.companion.models

/** A model the app can download. Pinned to one exact file: the URL names a commit, and the hash is checked. */
data class CatalogModel(
  val id: String,
  val displayName: String,
  val note: String,
  val url: String,
  val fileName: String,
  val sizeBytes: Long,
  val sha256: String,
)

object ModelCatalog {
  /** A plain name for a model file, for the Models tab. */
  fun friendlyName(fileName: String): String {
    val name = fileName.lowercase()
    if ("nemotron" in name) return "Nemotron 3.5 Bolt E4B"
    val size = when {
      "e4b" in name -> "Gemma 4 E4B"
      "e2b" in name -> "Gemma 4 E2B"
      else -> return "Your own model"
    }
    return if ("abliterated" in name) "$size, abliterated" else size
  }

  /** What a model file is good for, in a sentence. */
  fun describe(fileName: String): String {
    val name = fileName.lowercase()
    if ("nemotron" in name) return "Recommended: follows instructions and finishes jobs best."
    val kind = when {
      "e4b" in name -> "Smaller and quicker; gets more jobs wrong."
      "e2b" in name -> "Faster, but gets more jobs wrong."
      else -> return "A model file you added."
    }
    return if ("abliterated" in name) "$kind No refusals." else kind
  }

  /** The first is the one the app recommends. */
  val models = listOf(
    // NVIDIA's Gemma 4 E4B, trained further for tool use. Same architecture and prompt format, so the app's
    // Gemma path runs it unchanged.
    CatalogModel(
      id = "nemotron-3.5-bolt-e4b-q4_k_m",
      displayName = "Nemotron 3.5 Bolt E4B",
      note = "Recommended. NVIDIA's Gemma 4 E4B, trained for tool use. Needs about 8 GB of memory.",
      url = "https://huggingface.co/nvidia/NVIDIA-Nemotron-3.5-Bolt-E4B-4GB/resolve/f42033d1f1cbbb6c01610ee05d33644e7a611f49/Nemotron-3.5-Bolt-E4B-Q4_K_M.gguf",
      fileName = "Nemotron-3.5-Bolt-E4B-Q4_K_M.gguf",
      sizeBytes = 6_180_446_624L,
      sha256 = "813360d24b7a366bd376f6ad479d4064d33c00568a9ca69eee514832f31f6514",
    ),
    // The abliterated Q4_0 isn't on Hugging Face (huihui-ai only publishes the 15 GB source file; we
    // make the Q4_0 from it on the PC), so that one is pasted in for now.
    CatalogModel(
      id = "gemma-4-e4b-stock-q4_0",
      displayName = "Gemma 4 E4B",
      note = "Smaller and quicker, but finishes fewer jobs. Needs about 8 GB of memory.",
      url = "https://huggingface.co/ggml-org/gemma-4-E4B-it-GGUF/resolve/a69f018d7678a2b9f5e705f8903d6fb29b9b25dc/gemma-4-E4B-it-Q4_0.gguf",
      fileName = "gemma-4-E4B-it-Q4_0.gguf",
      sizeBytes = 4_590_807_392L,
      sha256 = "a555b900214b477d8880e7832e0b8925e139b0159640036b09fe472b6f2097f2",
    ),
  )
}
