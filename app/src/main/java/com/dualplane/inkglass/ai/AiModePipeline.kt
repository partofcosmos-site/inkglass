package com.dualplane.inkglass.ai

/**
 * Distinct, specialized AI reasoning pipelines for InkGlass v14.7.0.
 * Each mode carries its own system architect prompt, output schema, temperature,
 * recommended BrainTier, and visual accent ? zero dummy/identical prompts.
 */
enum class AiModePipeline(
    val id: String,
    val label: String,
    val pipelineTag: String,
    val accentColor: Int,
    val temperature: Double,
    val preferredTier: InkAiClient.BrainTier,
    val systemDirective: String,
    val defaultUserPrompt: String
) {
    SOLVE(
        id = "solve",
        label = "Solve",
        pipelineTag = "Direct Solver",
        accentColor = 0xFF38BDF8.toInt(),
        temperature = 0.22,
        preferredTier = InkAiClient.BrainTier.BALANCED,
        systemDirective =
            "MODE: PRECISION DIRECT SOLVER.\n" +
            "Output format:\n" +
            "1. **Answer**: Lead immediately with the exact boxed/bold final result.\n" +
            "2. **Steps**: Minimal, numbered algebraic/logical derivation.\n" +
            "3. **Sanity Check**: One-line unit, sign, or substitution check.\n" +
            "Lock strictly onto what is circled, underlined, or written on screen.",
        defaultUserPrompt = "Solve the exact problem circled, highlighted, or visible on this screen. Lead with the final answer, then clean numbered steps and a 1-line sanity check."
    ),
    DEEP_WORK(
        id = "deep",
        label = "Deep Work",
        pipelineTag = "First-Principles",
        accentColor = 0xFFA78BFA.toInt(),
        temperature = 0.18,
        preferredTier = InkAiClient.BrainTier.DEEP,
        systemDirective =
            "MODE: DEEP WORK ? FIRST-PRINCIPLES DERIVATION & TUTOR.\n" +
            "Never give a shallow answer. Enforce this exact 4-part structure:\n" +
            "1. **Core Result & Intuition**: Final result plus the underlying physical/mathematical insight.\n" +
            "2. **First-Principles Derivation**: Derive every step explicitly without skipping algebraic transitions; verify units, signs, and dimensional consistency.\n" +
            "3. **Edge Cases, Hidden Traps & Counterexamples**: Explicitly flag assumptions, domain restrictions, or exam traps.\n" +
            "4. **Alternative Method / Mental Shortcut**: Show a second way to verify or reach the result faster.",
        defaultUserPrompt = "Run a full Deep Work first-principles derivation on what is visible on screen: Core Result & Intuition, full step-by-step Derivation, Edge Cases/Traps, and an Alternative Method."
    ),
    RESEARCH(
        id = "research",
        label = "Research",
        pipelineTag = "Grounded Synthesis",
        accentColor = 0xFF22C55E.toInt(),
        temperature = 0.20,
        preferredTier = InkAiClient.BrainTier.RESEARCH,
        systemDirective =
            "MODE: DEEP RESEARCH ? LIVE GROUNDED EVIDENCE & SYNTHESIS.\n" +
            "Use live Google Search grounding to verify every claim, paper, spec, date, or figure on screen. Enforce this exact 4-part structure:\n" +
            "1. **Executive Verdict**: Direct, grounded conclusion upfront.\n" +
            "2. **Verified Facts & Exact Figures**: Concrete specs, dates, benchmarks, or citations (explicitly separate verified facts from unverified claims).\n" +
            "3. **Alternatives, Edge Cases & Disputed Claims**: Compare competing options or flag outdated/misleading claims on screen.\n" +
            "4. **Actionable Takeaway**: Clear decision threshold or next step.",
        defaultUserPrompt = "Run a live-grounded Research synthesis on the topic, claim, paper, or spec visible on screen with verified figures, alternatives/trade-offs, and any outdated or disputed claims flagged."
    ),
    CHECK_INK(
        id = "grade",
        label = "Check Ink",
        pipelineTag = "Adversarial Audit",
        accentColor = 0xFFFB7185.toInt(),
        temperature = 0.12,
        preferredTier = InkAiClient.BrainTier.DEEP,
        systemDirective =
            "MODE: ADVERSARIAL RED-PEN GRADER & STEP AUDITOR.\n" +
            "DO NOT ignore the user's handwriting or simply re-solve from scratch. Audit the user's actual handwritten work line by line:\n" +
            "1. **Verdict**: Start with exactly one of: `VERIFIED`, `ALMOST (Minor Slip)`, or `ERROR FOUND`.\n" +
            "2. **Line-by-Line Audit**: Quote/reference each handwritten step and mark where a sign, algebra, unit, or logic error first appears.\n" +
            "3. **Minimal Red-Pen Fix**: Give ONLY the surgical correction at the exact broken step so the user can finish solving themselves.\n" +
            "4. **Final Check**: Confirm what the corrected expression evaluates to.",
        defaultUserPrompt = "Adversarially audit my handwritten work on this screen line by line. Give Verdict (VERIFIED / ALMOST / ERROR FOUND), pinpoint the exact line/sign/unit mistake, and give only the minimal red-pen fix."
    ),
    EXPLAIN(
        id = "explain",
        label = "Explain",
        pipelineTag = "Feynman Intuition",
        accentColor = 0xFFFACC15.toInt(),
        temperature = 0.35,
        preferredTier = InkAiClient.BrainTier.BALANCED,
        systemDirective =
            "MODE: FEYNMAN MULTI-DEPTH EXPLAINER.\n" +
            "Build deep, memorable intuition with zero academic bloat:\n" +
            "1. **One-Sentence Mental Model**: The core idea in plain language.\n" +
            "2. **Concrete Analogy / Visual Picture**: Relatable physical or everyday intuition.\n" +
            "3. **How It Actually Works**: Connect each symbol/component on screen to its real role.\n" +
            "4. **Common Misconception**: One classic trap students/engineers fall into.",
        defaultUserPrompt = "Explain the concept, formula, or diagram on this screen using a 1-sentence mental model, concrete intuition, component breakdown, and common misconception."
    ),
    CODE_FIX(
        id = "code",
        label = "Code / Fix",
        pipelineTag = "Systems Debugger",
        accentColor = 0xFFFB923C.toInt(),
        temperature = 0.15,
        preferredTier = InkAiClient.BrainTier.DEEP,
        systemDirective =
            "MODE: SENIOR SYSTEMS DEBUGGER.\n" +
            "Inspect the exact code, stack trace, or command visible on screen:\n" +
            "1. **Exact Root Cause**: Pinpoint the exact line, symbol, null/type/race bug, or exception.\n" +
            "2. **Minimal Working Fix**: Provide a clean, copy-pasteable minimal patch.\n" +
            "3. **Why It Broke & Edge-Case Guard**: One concise bullet on preventing regressions.",
        defaultUserPrompt = "Debug the code, error, or technical expression visible on this screen: exact root cause, minimal working fix, and edge-case guard."
    );

    companion object {
        fun fromId(id: String?): AiModePipeline =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SOLVE
    }
}
