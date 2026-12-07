/*
 * © Copyright 2026-present by Fabius Dieciscudi. Licensed under the MIT License, see LICENSE.
 *
 */

package name.fabiusdieciscudi.booklatex.document

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.project.ProjectLocator
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import name.fabiusdieciscudi.booklatex.sound.SoundCommands
import name.fabiusdieciscudi.booklatex.sound.SoundPercent
import name.fabiusdieciscudi.booklatex.sound.SoundSpecs
import name.fabiusdieciscudi.booklatex.sound.SoundTextEdit

/**
 * Appends the missing `%` to every rendered command when the file is saved.
 *
 * The same hook the platform uses to strip trailing whitespace on save. Edits
 * run back to front so earlier insertions do not shift later offsets, and
 * undo-transparently, so the history does not gain a step the user never took.
 *
 * The document is never committed here. The platform forbids changing the PSI
 * while a file is being saved: the commit fails, the PSI is rebuilt from the text
 * as it was before the last edits, and the document still counts as committed.
 * From then on every offset is wrong, those of the `%` below and those of every
 * rendering, until the next edit. A document not yet committed -- saved right
 * after a keystroke, or after the platform has stripped its trailing spaces -- is
 * parsed apart instead: see [parsedNow].
 *
 * Documents with no file behind them -- the in-memory LaTeX fields of our own
 * dialogs, for instance -- have no project and drop out here.
 */
class TrailingPercentOnSave : FileDocumentManagerListener {

    override fun beforeDocumentSaving(document: Document) {
        if (!document.isWritable) return

        val virtualFile = FileDocumentManager.getInstance().getFile(document) ?: return
        val project = ProjectLocator.getInstance().guessProjectForFile(virtualFile) ?: return
        if (project.isDisposed) return

        val psiDocumentManager = PsiDocumentManager.getInstance(project)
        val openFile = psiDocumentManager.getPsiFile(document) ?: return
        if (openFile.language.id != LATEX_LANGUAGE_ID) return
        val psiFile = if (psiDocumentManager.isCommitted(document)) openFile else parsedNow(document, openFile) ?: return

        val edits = collectMissingPercents(document, psiFile).map { SoundTextEdit(it.startOffset, it.endOffset, PERCENT) } +
            soundPercents(document, psiFile)
        if (edits.isEmpty()) return

        CommandProcessor.getInstance().runUndoTransparentAction {
            ApplicationManager.getApplication().runWriteAction {
                edits.sortedByDescending { it.start }.forEach { edit ->
                    document.replaceString(edit.start, edit.end, edit.replacement)
                }
            }
        }
    }

    /** The text of [document] as it is now, parsed into a file of its own that nothing else sees. */
    private fun parsedNow(document: Document, openFile: PsiFile): PsiFile? =
        PsiFileFactory.getInstance(openFile.project)
            .createFileFromText(openFile.name, openFile.language, document.immutableCharSequence, false, false)

    /**
     * `\ambient` and `\sfx` follow rules of their own: see [SoundPercent]. A command
     * still without its `{name}` is being typed, and is left alone -- otherwise an
     * `\ambient` half-written in the middle of a line would break it in two.
     */
    private fun soundPercents(document: Document, psiFile: PsiFile): List<SoundTextEdit> =
        SoundCommands.all(psiFile).mapNotNull { command ->
            val spec = SoundSpecs.forCommand(command.name) ?: return@mapNotNull null
            SoundCommands.read(command, spec) ?: return@mapNotNull null
            val range = command.textRange
            if (range.endOffset > document.textLength) return@mapNotNull null
            SoundPercent.edit(document.charsSequence, range.startOffset, range.endOffset, spec)
        }

    private companion object {
        const val LATEX_LANGUAGE_ID = "Latex"
    }
}
