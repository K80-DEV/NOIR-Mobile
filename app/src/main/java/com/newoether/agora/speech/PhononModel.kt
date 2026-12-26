package com.newoether.agora.speech

/**
 * Phonon 31M by Gradium, an English voice under the Apache License 2.0, with the English voices of its catalog.
 * It runs in its own engine, see [PhononLibrary].
 */
internal val PHONON_ENGLISH = LocalTtsModel(
    id = "phonon-31m-en",
    displayName = "Phonon 31M (English)",
    kind = LocalTtsModelKind.PHONON,
    repo = "gradium/phonon-31m-en",
    revision = "a924866d9e6e2ad91fc3c797d3ef28587f021026",
    files = listOf(
        LocalTtsModelFile("model.q8.gguf", 64_512_352L, "a7d9aad2cd6dc66473f24a08bc6d2939030ef4d751ef82349361fbef3272dbae"),
        LocalTtsModelFile("config.json", 4_634L, "b5d0f88353638370d94035b7d73d7d6577c0554d78f8d7ecfd40490aae39ae85"),
        LocalTtsModelFile("tokenizer.json", 277_967L, "691a00068fa7b989f2f3e5ae5daa2d1a5bb319f2d5360deafcfb19a8bb6e7936"),
        LocalTtsModelFile("default-voice.safetensors", 256_136L, "dc537478eaadc1a5257fcda2e3501ab81e14c111a5d95a5838f350db2afd0f1a"),
    ) + PhononVoices.entries.map { voice ->
        LocalTtsModelFile(
            path = "voices/${voice.id}.safetensors", size = 256_136L, sha256 = voice.sha256,
            repoOverride = "gradium/phonon-voices", revisionOverride = "6eb682034a8b7ddf8b0cc14664975b93f1bcb403",
        )
    },
    voices = PhononVoices.entries.map { LocalTtsVoice(it.id, it.label) } + LocalTtsVoice("default", "Default"),
    defaultVoiceId = "NbpkqMVS3CJeq2j8",
)

private object PhononVoices {
    class Entry(val id: String, val label: String, val sha256: String)

    val entries = listOf(
        Entry("NbpkqMVS3CJeq2j8", "Zoey (US Female)", "97c7f8c253413574406ab80dd23f49c3ebb2517163b00a9bf86b9c4cf43e7e23"),
        Entry("NIWIOv5vTi5eRMj8", "Juniper (US Female)", "444378eb06b7c492b86e8fc7d13e4db1a3c0cf3e68891a960bf6f0a41a13ef35"),
        Entry("vjFyp2BcCyTlUmYb", "Everly (US Female)", "958ea94da14f46dd48c7f64adac11ed2ad2aa45f7ccd165dfebab5272664402e"),
        Entry("4SZHfMpw-p46Ywgs", "Harper (US Female)", "6b3da6e2d796a20c51af892c482bd6509fb88267a221aff83c870843dee2a123"),
        Entry("bXwrkHhURL1VFJdG", "Hadley (US Female)", "a879938aa9a2df0a8220bdadef88137929f71e887bd91e7db205bd5fa11661d2"),
        Entry("nGzMHMPAWGaJFHOo", "Delia (US Female)", "a0c3dcb91b2247eca56536be9ae8e8becc1c807b1136c5fe101552d6a155b24a"),
        Entry("Bla6SbVMczYnOhfK", "Marlowe (US Female)", "f739e8c4c76ee7f92e7c94a82002748c8cd22e99582ac49f7b9b94cd63786e18"),
        Entry("D6COLz20Hw7uh3UK", "Brooklyn (US Female)", "b7bf782fc1bc8b4f6200becee34d2b40f97a11bdcea0d0385e0880a3d70fda8f"),
        Entry("LMDIYE0Oa377Qh6Z", "Easton (US Male)", "45c582673cb20edb04ddcca2b5a8865ddfb0a82599efadb269021e87d20fbdd4"),
        Entry("40QrMVgAxFiUnP9f", "Micah (US Male)", "0de1098d1051686a138d068e83ff09deb5053328bc74ec9541a1fdb90bfc24da"),
        Entry("0zLApsZfVLLNaEGl", "Trevor (US Male)", "dc1341c8937af5534e6bbcc5c0fc5e7c10312229b59061228074f93683fe2261"),
        Entry("_6Aslh2DxfmnRLmP", "Russell (US Male)", "beae9e4030efce0a935fcb0f807dc0784d598bcaa87ad4aacb047436b1eaa411"),
        Entry("qIxlZ7Ei8KvWlyQH", "Preston (US Male)", "6e04b84d3ae8751b22bca0a4f63936f9cb648f4f2182b2d0788071ea1c0b68a1"),
        Entry("d9XCyhjo4JhkHF1d", "Miles (US Male)", "eab20e4f159b48cfbc01b1885804e24f681f80e7a64f909182763a4e3361bee8"),
        Entry("6MFfc37kq0sBjBjy", "Sterling (US Male)", "0447c106505097813fd0101518973934e288341b187adbfb2d0bf9b4c9a0c02e"),
        Entry("6PWnV0Nq4wu7RVBT", "Maeve (UK Female)", "56494ee67d533ad227ff0dfd0b1c13ff5aa91f1ad6e596e66c2986ba3005e844"),
        Entry("GgfEkEJtxZR7gnpy", "Freya (UK Female)", "eb3cd47418349e618408c16bea7153988b3ad04b41a6033039dd474a9a4dcd23"),
        Entry("uem82D50GRv2Dwma", "Pippa (UK Female)", "d41a8f01d6e33450f1ce062d332914da10beee99e585dab531750706f187c48a"),
        Entry("y9bQqIDnyxwqK01t", "Elodie-Rose (UK Female)", "21eade9d83b2e66b9364e1b6cd999a3a6704c000a71f27f34e05ace5cdfd58bb"),
        Entry("gDT1nz7Ie36ZhL-C", "Imogen (UK Female)", "1980ab3c35fa98a25b5f3b5e643fd852e14ca8a12a4a26b06aaf1abf2a8c68b1"),
        Entry("m9MxpY6IUGXtWp76", "Lottie (UK Female)", "a906ebf17e43fded12b3d6bd077abb2df33bc86eff51c1beeb82e5d416527db3"),
        Entry("gfP44RlHwr2kEwk7", "Bryony (UK Female)", "bcc207a73b7885e45b49ab633d3377a10158292e3a7cef9cd6764ad107f1cb9b"),
        Entry("4rdlkbxRv4m3UQTW", "Tilly (UK Female)", "1825368996affd46d115dc77a8e3b0b07dbc375e86109f8e3db44897d842c079"),
        Entry("X6NceqF285Gr04gb", "Alfie (UK Male)", "4de75497fff3030168e8aa6dca23ffeb332b1bc8c25d0bf3507ceadac953ae9c"),
        Entry("YyKcxPG7iIgS3jsK", "Hugh (UK Male)", "3169d74b47a54d1eb15e4c243f56393abe9fe90c7e1c308ecf96ee67618b152a"),
        Entry("zUCxzrOrugTSis03", "Edwin (UK Male)", "ff1d0735b8b45710462b1d1f846da040f970c6eb62c7c2f36dbfb8e5bde74f1e"),
        Entry("JOW0vchyswkQUMDS", "Spencer (UK Male)", "cc9ac1107b0ffce282374a19beb7bfa95847724e6b7afbac991b4ae4277d5e6d"),
        Entry("dME3IWyZBvmh1n1q", "Toby (UK Male)", "09ab315c7f4b72b4d71e66cb756184cedfb1f14d222d096e115bf95bfe7b29dc"),
        Entry("Zn7g6NxLqXlJb7Qi", "Teddy (UK Male)", "baea0ea9506f3237a5ebfc61afb7c72dbd189c5603b199ef42fbb00dbda379e0"),
        Entry("CF0NgaMwHMMrHZn0", "Reuben (UK Male)", "dc537478eaadc1a5257fcda2e3501ab81e14c111a5d95a5838f350db2afd0f1a"),
        Entry("xPDpsV3F592srkjA", "Captain Silas Blackwater (Character)", "a09f615b0084980ebc4076d71550bf73ccd8d4df076bbbee4a9beb523a1379d9"),
        Entry("nOykTmcH9ydsGGIc", "Morwenna of the Deep (Character)", "2ff2db91e70648623df8d42c0dcd7c336b2f14cb4362d602a20f292a4d862154"),
        Entry("lX3LavMNdlIbgEHH", "Old Mortlake (Character)", "d3f9429205e5906dcd3c78edaf7c9d5148c7e389e34c82c86f72f154adb5d923"),
        Entry("dGyGDKo2osj7h3s7", "Azgorath (Character)", "83900e020c14946426614c6553c5a138ba6277e1aaa69832223bd0f0f8b73893"),
        Entry("cXoIXJ2llS8S0WOW", "Fennick the Young Elf (Character)", "a05944e4c69d61d10d66f689175ba0b081930df2d77b22f04d00ac40d3d69ecb"),
        Entry("GXaSqMEmOg12OIYb", "The Thing Under the Stairs (Character)", "bfa37bac98aefbb9de80f792c47d01a0f9e3b94e73776169040c249c8b722759"),
        Entry("xO8xQo3BrB8FuI6J", "Vyrmathrax the Ancient (Character)", "63ab4b15427844a804480a1603774262e8903dee33cb279e2749860dbfaedd10"),
        Entry("cYtsRSxV5q9IMehn", "Grub the Ogre (Character)", "b30fa847686ec1eb6be8c5bea4b6a5c5076ea66c3ff053cf98210a155d8aad1e"),
        Entry("gSgG5Tor0GPEnqzC", "Master Aldric (Character)", "a83430cc022b85c83753f859f9e44f406651646dab994fced8ef7a9a88005971"),
        Entry("NIWoEurJHMJjyUTe", "The Snow Queen (Character)", "bc8a8fcb95bb4f32d2d4376aa69d81b186b3ba2f8e9b6cb6a403b2b194590e85"),
        Entry("y2eiKxtQo2B67deU", "Sir Bramwell (Character)", "b3cea6789aeb58822af16ba08c4e5105d7febb840dcb67b47f426c19d1a8f209"),
        Entry("QXNr0SvkukLB4wPq", "Fairy Godmother (Character)", "f390c09f5e279c0f2171995a534b92f5ca5c83443906879da68fc27445f89d89"),
    )
}
