package org.thoughtcrime.securesms.agents;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.format.Formatter;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.b44t.messenger.DcContext;
import org.thoughtcrime.securesms.PassphraseRequiredActionBarActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.util.ViewUtil;

/**
 * The conversation with the language model on the device. The chat with the agent offers it when
 * nobody answered a message, see {@link AgentSilence}.
 *
 * <p>Nothing written here is sent anywhere: the model runs on the device, and the conversation is
 * kept in the settings of the profile, see {@link LocalChatStore}.
 */
public class LocalChatActivity extends PassphraseRequiredActionBarActivity {
  private static final String TAG = LocalChatActivity.class.getSimpleName();

  /** The message nobody answered; it is asked right away. */
  private static final String EXTRA_QUESTION = "question";

  /**
   * Given to the model before the conversation. In English, which small models follow best; the
   * model is told to answer in the language of the user.
   */
  private static final String INSTRUCTION =
      "You are a helpful assistant that runs on the phone of the user, without access to the"
          + " internet, to messages or to files. Answer briefly and in the language of the last"
          + " message of the user. Write plain text without Markdown. If you do not know"
          + " something, say so.";

  private DcContext dcContext;
  private @Nullable LocalModel model;
  private LocalChat chat;
  private LocalModel.Status status = LocalModel.Status.UNAVAILABLE;

  /** What the model has written of the answer it is writing; null if it is not writing. */
  private @Nullable String answerInProgress;

  private TurnAdapter adapter;
  private RecyclerView list;
  private EditText input;
  private View sendButton;
  private View statusPanel;
  private TextView statusText;
  private ProgressBar statusProgress;
  private Button statusButton;

  /**
   * Opens the conversation and asks the model what nobody answered.
   *
   * @param question what to ask; empty to only open the conversation
   */
  public static void ask(@NonNull Activity activity, @NonNull String question) {
    Intent intent = new Intent(activity, LocalChatActivity.class);
    intent.putExtra(EXTRA_QUESTION, question);
    activity.startActivity(intent);
  }

  @Override
  protected void onCreate(Bundle bundle, boolean ready) {
    setContentView(R.layout.activity_local_chat);
    dcContext = DcHelper.getContext(this);
    model = LocalModels.create(this);
    chat = LocalChatStore.get(dcContext);

    getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    getSupportActionBar().setTitle(R.string.eid_local_model_title);
    ViewUtil.applyWindowInsets(findViewById(R.id.local_chat_content));

    list = findViewById(R.id.local_chat_list);
    input = findViewById(R.id.local_chat_input);
    sendButton = findViewById(R.id.local_chat_send);
    statusPanel = findViewById(R.id.local_chat_status);
    statusText = findViewById(R.id.local_chat_status_text);
    statusProgress = findViewById(R.id.local_chat_status_progress);
    statusButton = findViewById(R.id.local_chat_status_button);

    LinearLayoutManager layoutManager = new LinearLayoutManager(this);
    layoutManager.setStackFromEnd(true);
    list.setLayoutManager(layoutManager);
    adapter = new TurnAdapter();
    list.setAdapter(adapter);
    sendButton.setOnClickListener(v -> sendInput());

    String question = bundle == null ? getIntent().getStringExtra(EXTRA_QUESTION) : null;
    if (question != null && !question.trim().isEmpty()) {
      addQuestion(question.trim());
    }
    updateControls();
    checkStatus();
  }

  @Override
  protected void onDestroy() {
    if (model != null) {
      model.close();
    }
    super.onDestroy();
  }

  @Override
  public boolean onCreateOptionsMenu(Menu menu) {
    menu.add(Menu.NONE, R.id.menu_clear_chat, Menu.NONE, R.string.clear_chat);
    return super.onCreateOptionsMenu(menu);
  }

  @Override
  public boolean onOptionsItemSelected(@NonNull MenuItem item) {
    if (item.getItemId() == android.R.id.home) {
      finish();
      return true;
    } else if (item.getItemId() == R.id.menu_clear_chat) {
      confirmClear();
      return true;
    }
    return super.onOptionsItemSelected(item);
  }

  private void confirmClear() {
    if (chat.isEmpty() || answerInProgress != null) {
      return;
    }
    new AlertDialog.Builder(this)
        .setMessage(R.string.eid_local_model_clear_confirm)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(
            R.string.clear_chat,
            (dialog, which) -> {
              chat.clear();
              LocalChatStore.set(dcContext, chat);
              adapter.notifyDataSetChanged();
            })
        .show();
  }

  private void checkStatus() {
    if (model == null) {
      showStatus(LocalModel.Status.UNAVAILABLE);
      return;
    }
    model.checkStatus(this::showStatus);
  }

  private void showStatus(@NonNull LocalModel.Status newStatus) {
    if (isFinishing()) {
      return;
    }
    status = newStatus;
    // which model it is may be known only now
    getSupportActionBar()
        .setSubtitle(
            model == null || newStatus == LocalModel.Status.UNAVAILABLE
                ? null
                : getString(R.string.eid_local_model_subtitle, model.name()));
    statusProgress.setVisibility(View.GONE);
    statusButton.setVisibility(View.GONE);
    switch (newStatus) {
      case READY:
        statusPanel.setVisibility(View.GONE);
        break;
      case DOWNLOADABLE:
        statusPanel.setVisibility(View.VISIBLE);
        statusText.setText(
            model != null && model.downloadSize() > 0
                ? getString(
                    R.string.eid_local_model_downloadable_size,
                    modelName(),
                    Formatter.formatShortFileSize(this, model.downloadSize()))
                : getString(R.string.eid_local_model_downloadable, modelName()));
        statusButton.setText(R.string.download);
        statusButton.setVisibility(View.VISIBLE);
        statusButton.setOnClickListener(v -> download());
        break;
      case DOWNLOADING:
        statusPanel.setVisibility(View.VISIBLE);
        statusText.setText(getString(R.string.eid_local_model_downloading, modelName()));
        statusProgress.setIndeterminate(true);
        statusProgress.setVisibility(View.VISIBLE);
        // the download may have been started elsewhere: following it is the same as starting it
        download();
        break;
      default:
        statusPanel.setVisibility(View.VISIBLE);
        statusText.setText(R.string.eid_local_model_unavailable);
    }
    updateControls();
    if (newStatus == LocalModel.Status.READY && chat.awaitsAnswer()) {
      answer();
    }
  }

  private String modelName() {
    return model == null ? "" : model.name();
  }

  private boolean downloading;

  private void download() {
    if (model == null || downloading) {
      return;
    }
    downloading = true;
    statusButton.setVisibility(View.GONE);
    statusText.setText(getString(R.string.eid_local_model_downloading, modelName()));
    statusProgress.setIndeterminate(true);
    statusProgress.setVisibility(View.VISIBLE);
    model.download(
        new LocalModel.DownloadListener() {
          @Override
          public void onProgress(long bytes, long total) {
            if (total > 0) {
              statusProgress.setIndeterminate(false);
              statusProgress.setMax(1000);
              statusProgress.setProgress((int) Math.min(1000, bytes * 1000 / total));
            }
          }

          @Override
          public void onDone() {
            downloading = false;
            showStatus(LocalModel.Status.READY);
          }

          @Override
          public void onError(@NonNull Exception e) {
            Log.w(TAG, "Fetching the model failed", e);
            downloading = false;
            showStatus(LocalModel.Status.DOWNLOADABLE);
            statusText.setText(
                getString(R.string.eid_local_model_download_error, String.valueOf(e.getMessage())));
          }
        });
  }

  private void sendInput() {
    String question = input.getText().toString().trim();
    if (question.isEmpty() || answerInProgress != null) {
      return;
    }
    input.setText("");
    addQuestion(question);
    if (status == LocalModel.Status.READY) {
      answer();
    }
  }

  private void addQuestion(String question) {
    chat.addQuestion(question);
    LocalChatStore.set(dcContext, chat);
    if (adapter != null) {
      adapter.notifyDataSetChanged();
      scrollToEnd();
    }
  }

  /** Lets the model answer the last question. */
  private void answer() {
    if (model == null || answerInProgress != null) {
      return;
    }
    answerInProgress = "";
    statusPanel.setVisibility(View.GONE);
    updateControls();
    adapter.notifyDataSetChanged();
    scrollToEnd();
    model.answer(
        INSTRUCTION,
        chat.recent(model.maxPromptChars()),
        new LocalModel.AnswerListener() {
          @Override
          public void onText(@NonNull String answerSoFar) {
            if (answerInProgress == null) {
              return;
            }
            answerInProgress = answerSoFar.trim();
            adapter.notifyItemChanged(adapter.getItemCount() - 1);
            scrollToEnd();
          }

          @Override
          public void onDone(@NonNull String answer) {
            answerInProgress = null;
            String clean = answer.trim();
            if (clean.isEmpty()) {
              showAnswerError(getString(R.string.eid_local_model_no_answer));
            } else {
              chat.addAnswer(clean);
              LocalChatStore.set(dcContext, chat);
            }
            adapter.notifyDataSetChanged();
            scrollToEnd();
            updateControls();
          }

          @Override
          public void onError(@NonNull Exception e) {
            Log.w(TAG, "The model did not answer", e);
            answerInProgress = null;
            adapter.notifyDataSetChanged();
            updateControls();
            showAnswerError(
                getString(R.string.eid_local_model_error, String.valueOf(e.getMessage())));
          }
        });
  }

  /** The question stays unanswered; the user may let the model try again. */
  private void showAnswerError(String message) {
    if (isFinishing()) {
      return;
    }
    statusPanel.setVisibility(View.VISIBLE);
    statusProgress.setVisibility(View.GONE);
    statusText.setText(message);
    statusButton.setText(R.string.eid_local_model_retry);
    statusButton.setVisibility(View.VISIBLE);
    statusButton.setOnClickListener(v -> answer());
  }

  private void updateControls() {
    boolean canWrite = status != LocalModel.Status.UNAVAILABLE && answerInProgress == null;
    sendButton.setEnabled(canWrite);
    sendButton.setAlpha(canWrite ? 1f : 0.4f);
    findViewById(R.id.local_chat_input_row)
        .setVisibility(status == LocalModel.Status.UNAVAILABLE ? View.GONE : View.VISIBLE);
  }

  private void scrollToEnd() {
    int count = adapter.getItemCount();
    if (count > 0) {
      list.scrollToPosition(count - 1);
    }
  }

  private static class TurnHolder extends RecyclerView.ViewHolder {
    final TextView text;

    TurnHolder(View view) {
      super(view);
      text = view.findViewById(R.id.local_chat_item_text);
    }
  }

  /** The turns of the conversation, followed by the answer the model is writing. */
  private class TurnAdapter extends RecyclerView.Adapter<TurnHolder> {
    @Override
    public int getItemCount() {
      return chat.turns().size() + (answerInProgress == null ? 0 : 1);
    }

    @NonNull
    @Override
    public TurnHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      TurnHolder holder =
          new TurnHolder(
              LayoutInflater.from(parent.getContext())
                  .inflate(R.layout.local_chat_item, parent, false));
      // a bubble leaves room at the side of the other one
      holder.text.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.82f));
      return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull TurnHolder holder, int position) {
      boolean fromUser;
      String text;
      if (position < chat.turns().size()) {
        LocalChat.Turn turn = chat.turns().get(position);
        fromUser = turn.fromUser;
        text = turn.text;
      } else {
        fromUser = false;
        text = answerInProgress == null || answerInProgress.isEmpty() ? "…" : answerInProgress;
      }
      holder.text.setText(text);
      holder.text.setBackgroundResource(
          fromUser ? R.drawable.eid_card_tint_bg : R.drawable.eid_card_bg);
      FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) holder.text.getLayoutParams();
      params.gravity = fromUser ? Gravity.END : Gravity.START;
      holder.text.setLayoutParams(params);
    }
  }
}
