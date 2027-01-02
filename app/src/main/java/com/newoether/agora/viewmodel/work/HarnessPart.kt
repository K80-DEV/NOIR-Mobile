package com.newoether.agora.viewmodel.work

/**
 * What can be turned off one by one in the developer options, to find out what helps a model. All of it is on by default.
 * The ids are those of `_DEV_FEATURES` on the NOIR server. That an answer is not there twice is no option.
 */
enum class HarnessPart(val id: String, val check: Boolean = false) {
    REMIND("remind"), TOGETHER("together"), BACKGROUND("background"), REPEATED("repeated"), TIDY("tidy"), ERROR_LINES("error-lines"),
    CHECKS("checks", true), SPEAK("speak", true), UNCHECKED("unchecked", true), WORSE("worse", true), LEFT_OVER("left-over", true), CUT_OFF("cut-off", true), LOOSE_TYPES("loose-types", true),
    OUTPUT_HINTS("output-hints", true), WIDE_SEARCH("wide-search", true), USE_EDIT_TOOLS("use-edit-tools", true), ONE_BY_ONE("one-by-one", true);

    val isOn: Boolean get() = id !in WorkWatch.options.off
}
