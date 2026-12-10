/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.dictionary.client.event;

import stroom.docref.DocRef;
import stroom.pipeline.stepping.client.event.SteppingCodeChangeEvent.Approver;

import com.google.gwt.event.shared.EventHandler;
import com.google.gwt.event.shared.GwtEvent;
import com.google.gwt.event.shared.HasHandlers;

/// Asks an open Dictionary's tab to do something with new words proposed in the AI chat: put them in its Words
/// editor in place of its own words (unsaved), say whether an applied change can still be undone, or undo it. The
/// chat fires this rather than using the Dictionary's tab directly, so that it needs nothing from the dictionary
/// screens to compile. A dictionary's imports are not changed.
///
/// Events are handled straight away, so once fired, [#isHandled()] says whether an open Dictionary took it, and the
/// other results can be read.
public class DictionaryWordsChangeEvent extends GwtEvent<DictionaryWordsChangeEvent.Handler> {

    private static Type<Handler> TYPE;

    private final Operation operation;
    private final DocRef dictionary;
    private final String baseWords;
    private final String proposedWords;
    private final Approver approver;
    private final Runnable onApplied;

    private boolean handled;
    private boolean canUndo;
    private boolean undone;
    private String message;

    private DictionaryWordsChangeEvent(final Operation operation,
                                       final DocRef dictionary,
                                       final String baseWords,
                                       final String proposedWords,
                                       final Approver approver,
                                       final Runnable onApplied) {
        this.operation = operation;
        this.dictionary = dictionary;
        this.baseWords = baseWords;
        this.proposedWords = proposedWords;
        this.approver = approver;
        this.onApplied = onApplied;
    }

    /// Asks the Dictionary's tab to put new words in its Words editor, once the approver allows it.
    ///
    /// @param handlers      Where to fire it.
    /// @param dictionary    The Dictionary.
    /// @param baseWords     The words (its own, as text) the change was proposed against.
    /// @param proposedWords The new words, one a line.
    /// @param approver      Asked before the change is applied (e.g. to record it on the server).
    /// @param onApplied     Called once the change has been applied.
    /// @return The event, once handled.
    public static DictionaryWordsChangeEvent fireApply(final HasHandlers handlers,
                                                       final DocRef dictionary,
                                                       final String baseWords,
                                                       final String proposedWords,
                                                       final Approver approver,
                                                       final Runnable onApplied) {
        return fire(handlers, new DictionaryWordsChangeEvent(Operation.APPLY, dictionary, baseWords, proposedWords,
                approver, onApplied));
    }

    /// Asks the Dictionary's tab whether the change last applied to it can still be undone, i.e. its editor still
    /// holds exactly the applied words.
    ///
    /// @param handlers   Where to fire it.
    /// @param dictionary The Dictionary.
    /// @return The event, once handled.
    public static DictionaryWordsChangeEvent fireCanUndo(final HasHandlers handlers, final DocRef dictionary) {
        return fire(handlers, new DictionaryWordsChangeEvent(Operation.CAN_UNDO, dictionary, null, null, null, null));
    }

    /// Asks the Dictionary's tab to put back the words its editor held before the change last applied.
    ///
    /// @param handlers   Where to fire it.
    /// @param dictionary The Dictionary.
    /// @return The event, once handled.
    public static DictionaryWordsChangeEvent fireUndo(final HasHandlers handlers, final DocRef dictionary) {
        return fire(handlers, new DictionaryWordsChangeEvent(Operation.UNDO, dictionary, null, null, null, null));
    }

    private static DictionaryWordsChangeEvent fire(final HasHandlers handlers, final DictionaryWordsChangeEvent event) {
        handlers.fireEvent(event);
        return event;
    }

    /// @return The event's type.
    public static Type<Handler> getType() {
        if (TYPE == null) {
            TYPE = new Type<>();
        }
        return TYPE;
    }

    @Override
    public Type<Handler> getAssociatedType() {
        return getType();
    }

    @Override
    protected void dispatch(final Handler handler) {
        handler.onDictionaryWordsChange(this);
    }

    /// @return What is asked.
    public Operation getOperation() {
        return operation;
    }

    /// @return The Dictionary.
    public DocRef getDictionary() {
        return dictionary;
    }

    /// @return The words the change was proposed against, or null.
    public String getBaseWords() {
        return baseWords;
    }

    /// @return The new words, or null.
    public String getProposedWords() {
        return proposedWords;
    }

    /// @return Asked before the change is applied, or null.
    public Approver getApprover() {
        return approver;
    }

    /// @return Called once the change has been applied, or null.
    public Runnable getOnApplied() {
        return onApplied;
    }

    /// @return True if an open Dictionary took the event.
    public boolean isHandled() {
        return handled;
    }

    /// Marks the event as taken by an open Dictionary.
    ///
    /// @param message Something to tell the user, e.g. why the change can't be applied, or null.
    public void setHandled(final String message) {
        this.handled = true;
        this.message = message;
    }

    /// @return Something to tell the user, or null.
    public String getMessage() {
        return message;
    }

    /// @return For [Operation#CAN_UNDO], true if the change can still be undone.
    public boolean isCanUndo() {
        return canUndo;
    }

    /// @param canUndo For [Operation#CAN_UNDO], true if the change can still be undone.
    public void setCanUndo(final boolean canUndo) {
        this.canUndo = canUndo;
    }

    /// @return For [Operation#UNDO], true if the change was undone.
    public boolean isUndone() {
        return undone;
    }

    /// @param undone For [Operation#UNDO], true if the change was undone.
    public void setUndone(final boolean undone) {
        this.undone = undone;
    }


    // --------------------------------------------------------------------------------


    /// What the chat asks of the Dictionary.
    public enum Operation {
        /// Put the new words in the editor.
        APPLY,
        /// Say whether the change last applied can still be undone.
        CAN_UNDO,
        /// Undo the change last applied.
        UNDO
    }


    // --------------------------------------------------------------------------------


    /// Handles [DictionaryWordsChangeEvent].
    public interface Handler extends EventHandler {

        /// @param event The event.
        void onDictionaryWordsChange(DictionaryWordsChangeEvent event);
    }
}
