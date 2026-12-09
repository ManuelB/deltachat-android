package org.thoughtcrime.securesms;

import static org.thoughtcrime.securesms.connect.DcHelper.CONFIG_PROXY_ENABLED;
import static org.thoughtcrime.securesms.connect.DcHelper.CONFIG_PROXY_URL;

import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.loader.app.LoaderManager;
import chat.delta.rpc.Rpc;
import chat.delta.rpc.RpcException;
import chat.delta.rpc.types.EnteredLoginParam;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcEvent;
import com.b44t.messenger.DcLot;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;
import com.google.android.material.textfield.TextInputLayout;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.thoughtcrime.securesms.components.AvatarSelector;
import org.thoughtcrime.securesms.connect.DcEventCenter;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.contacts.avatars.ResourceContactPhoto;
import org.thoughtcrime.securesms.keys.KeyImportHelper;
import org.thoughtcrime.securesms.mms.AttachmentManager;
import org.thoughtcrime.securesms.mms.GlideApp;
import org.thoughtcrime.securesms.payments.WalletImport;
import org.thoughtcrime.securesms.payments.WalletStore;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.permissions.Permissions;
import org.thoughtcrime.securesms.profiles.AvatarHelper;
import org.thoughtcrime.securesms.proxy.ProxySettingsActivity;
import org.thoughtcrime.securesms.qr.ProfileSetupQr;
import org.thoughtcrime.securesms.qr.RegistrationQrActivity;
import org.thoughtcrime.securesms.relay.EditRelayActivity;
import org.thoughtcrime.securesms.relay.RelayListActivity;
import org.thoughtcrime.securesms.scribbles.ScribbleActivity;
import org.thoughtcrime.securesms.util.Prefs;
import org.thoughtcrime.securesms.util.Util;
import org.thoughtcrime.securesms.util.ViewUtil;
import org.thoughtcrime.securesms.util.views.ProgressDialog;

public class InstantOnboardingActivity extends BaseActionBarActivity
    implements DcEventCenter.DcEventDelegate {

  private static final String TAG = "InstantOnboardingActv";
  private static final String DCACCOUNT = "dcaccount";
  private static final String DCLOGIN = "dclogin";

  private static final int REQUEST_CODE_AVATAR = 1;

  private ImageView avatar;
  private EditText name;
  private TextInputLayout nameInputLayout;
  private TextView invitationText;
  private TextView providerText;
  private TextView privacyPolicyBtn;

  private boolean avatarChanged;
  private boolean imageLoaded;
  private String providerHost;
  private String providerQrData;
  private String inviteQr;
  private DcLot parsedQrData;
  private boolean isContactInvitation;
  private boolean isJoinInvitation;

  private AttachmentManager attachmentManager;
  private Bitmap avatarBmp;

  private @Nullable ProgressDialog progressDialog;
  private boolean cancelled;

  private DcContext dcContext;

  private ExecutorService executor = Executors.newSingleThreadExecutor();

  @Override
  public void onCreate(Bundle bundle) {
    super.onCreate(bundle);
    setContentView(R.layout.instant_onboarding_activity);
    getSupportActionBar().setDisplayHomeAsUpEnabled(true);

    boolean configured = DcHelper.getContext(this).isConfigured() == 1;

    if (configured) {
      // if account is configured it means we didn't come from Welcome screen nor from QR scanner,
      // instead, user clicked a dcaccount:// URI directly, so we need to just offer to add a new
      // relay
      Uri uri = getIntent().getData();
      if (uri != null) {
        Intent intent = new Intent(this, RelayListActivity.class);
        intent.putExtra(RelayListActivity.EXTRA_QR_DATA, uri.toString());
        startActivity(intent);
      }
      finish();
      return;
    }

    attachmentManager = new AttachmentManager(this, () -> {});
    avatarChanged = false;
    registerForEvents();
    initializeResources();
    initializeProfile();
    handleIntent();
    updateProvider();
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    handleIntent();
  }

  @Override
  public boolean onPrepareOptionsMenu(Menu menu) {
    menu.clear();
    getMenuInflater().inflate(R.menu.instant_onboarding_menu, menu);
    MenuItem proxyItem = menu.findItem(R.id.menu_proxy_settings);
    if (TextUtils.isEmpty(DcHelper.get(this, CONFIG_PROXY_URL))) {
      proxyItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
    } else {
      boolean proxyEnabled = DcHelper.getInt(this, CONFIG_PROXY_ENABLED) == 1;
      proxyItem.setIcon(
          proxyEnabled ? R.drawable.ic_proxy_enabled_24 : R.drawable.ic_proxy_disabled_24);
      proxyItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
    }
    return super.onPrepareOptionsMenu(menu);
  }

  @Override
  public boolean onOptionsItemSelected(@NonNull MenuItem item) {
    super.onOptionsItemSelected(item);

    int itemId = item.getItemId();
    if (itemId == android.R.id.home) {
      getOnBackPressedDispatcher().onBackPressed();
      return true;
    } else if (itemId == R.id.menu_email_login) {
      startActivity(new Intent(this, EditRelayActivity.class));
      return true;
    } else if (itemId == R.id.menu_proxy_settings) {
      startActivity(new Intent(this, ProxySettingsActivity.class));
      return true;
    } else if (itemId == R.id.menu_view_log) {
      startActivity(new Intent(this, LogViewActivity.class));
      return true;
    } else if (itemId == R.id.menu_team_profile) {
      onTeamProfileOptionSelected();
      return true;
    }

    return false;
  }

  private void onTeamProfileOptionSelected() {
    final boolean isTeamProfile = dcContext.isTeamProfile();

    new AlertDialog.Builder(this)
        .setTitle(R.string.create_team_profile)
        .setMessage(R.string.team_profile_explain)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(
            isTeamProfile ? R.string.disable : R.string.create_team_profile,
            (d, w) -> {
              dcContext.setConfig("team_profile", isTeamProfile ? "0" : "1");
              runOnUiThread(this::updateToProfileMode);
            })
        .show();
  }

  private void updateToProfileMode() {
    if (dcContext != null && dcContext.isTeamProfile()) {
      nameInputLayout.setHint(R.string.team_name);
      getSupportActionBar().setTitle(R.string.create_team_profile);
    } else {
      nameInputLayout.setHint(R.string.pref_your_name);
      getSupportActionBar().setTitle(R.string.onboarding_create_instant_account);
    }
  }

  @Override
  public void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);

    if (resultCode != RESULT_OK) {
      return;
    }

    switch (requestCode) {
      case REQUEST_CODE_AVATAR:
        Uri inputFile = (data != null ? data.getData() : null);
        onFileSelected(inputFile);
        break;

      case ScribbleActivity.SCRIBBLE_REQUEST_CODE:
        setAvatarView(data.getData());
        break;

      case IntentIntegrator.REQUEST_CODE:
        String qrRaw = data.getStringExtra(RegistrationQrActivity.QRDATA_EXTRA);
        if (qrRaw == null) {
          IntentResult scanResult = IntentIntegrator.parseActivityResult(resultCode, data);
          qrRaw = scanResult.getContents();
        }
        if (qrRaw != null) {
          setProviderFromQr(qrRaw);
        }
        break;
    }
  }

  private void setProviderFromQr(String rawQr) {
    if (ProfileSetupQr.isProfileSetupQr(rawQr)) {
      // contains password and private key and is handled here, the core does not know the format
      confirmProfileSetup(rawQr);
      return;
    }

    DcLot qrParsed = dcContext.checkQr(rawQr);
    switch (qrParsed.getState()) {
      case DcContext.DC_QR_LOGIN:
      case DcContext.DC_QR_ACCOUNT:
        providerHost = qrParsed.getText1();
        providerQrData = rawQr;
        updateProvider();
        break;
      case DcContext.DC_QR_ASK_VERIFYCONTACT:
        isContactInvitation = true;
        inviteQr = rawQr;
        parsedQrData = qrParsed;
        updateProvider();
        break;
      case DcContext.DC_QR_ASK_JOIN_BROADCAST:
      case DcContext.DC_QR_ASK_VERIFYGROUP:
        isJoinInvitation = true;
        inviteQr = rawQr;
        parsedQrData = qrParsed;
        updateProvider();
        break;
      default:
        new AlertDialog.Builder(this)
            .setMessage(R.string.qraccount_qr_code_cannot_be_used)
            .setPositiveButton(R.string.ok, null)
            .show();
    }
  }

  @Override
  public void onRequestPermissionsResult(
      int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    Permissions.onRequestPermissionsResult(this, requestCode, permissions, grantResults);
  }

  @Override
  protected void onPause() {
    super.onPause();

    // Save display name and avatar in the unconfigured profile.
    // If the currently selected profile is configured, then this means that
    // rollbackAccountCreation()
    // was called (see handleOnBackPressed() above), i.e. the newly created profile was removed
    // already
    // and we can't save the display name & avatar.
    if (DcHelper.getContext(this).isConfigured() == 0) {
      final String displayName = name.getText().toString();
      DcHelper.set(
          this, DcHelper.CONFIG_DISPLAY_NAME, TextUtils.isEmpty(displayName) ? null : displayName);

      if (avatarChanged) {
        try {
          AvatarHelper.setSelfAvatar(InstantOnboardingActivity.this, avatarBmp);
          Prefs.setProfileAvatarId(InstantOnboardingActivity.this, new SecureRandom().nextInt());
          avatarChanged = false;
        } catch (IOException e) {
          Log.e(TAG, "Failed to save avatar", e);
        }
      }
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    invalidateOptionsMenu();
  }

  @Override
  public void onDestroy() {
    super.onDestroy();
    DcHelper.getEventCenter(this).removeObservers(this);
    executor.shutdown();
  }

  private void handleIntent() {
    if (getIntent() != null && Intent.ACTION_VIEW.equals(getIntent().getAction())) {
      Uri uri = getIntent().getData();
      if (uri == null) return;

      if (uri.getScheme().equalsIgnoreCase(DCACCOUNT)
          || uri.getScheme().equalsIgnoreCase(DCLOGIN)) {
        setProviderFromQr(uri.toString());
      }
    }
  }

  private void setAvatarView(Uri output) {
    GlideApp.with(this)
        .asBitmap()
        .load(output)
        .skipMemoryCache(true)
        .diskCacheStrategy(DiskCacheStrategy.NONE)
        .centerCrop()
        .override(AvatarHelper.AVATAR_SIZE, AvatarHelper.AVATAR_SIZE)
        .into(
            new CustomTarget<Bitmap>() {
              @Override
              public void onResourceReady(
                  @NonNull Bitmap resource, Transition<? super Bitmap> transition) {
                avatarChanged = true;
                imageLoaded = true;
                avatarBmp = resource;
              }

              @Override
              public void onLoadCleared(@Nullable Drawable placeholder) {}
            });
    GlideApp.with(this)
        .load(output)
        .circleCrop()
        .skipMemoryCache(true)
        .diskCacheStrategy(DiskCacheStrategy.NONE)
        .into(avatar);
  }

  private void onFileSelected(Uri inputFile) {
    if (inputFile == null) {
      inputFile = attachmentManager.getImageCaptureUri();
    }

    AvatarHelper.cropAvatar(this, inputFile);
  }

  private void initializeResources() {
    this.avatar = findViewById(R.id.avatar);
    this.name = findViewById(R.id.name_text);
    this.nameInputLayout = findViewById(R.id.name);
    this.invitationText = findViewById(R.id.invitation_label);
    this.providerText = findViewById(R.id.provider_label);
    this.privacyPolicyBtn = findViewById(R.id.privacy_policy_button);

    // add padding to avoid content hidden behind system bars
    ViewUtil.applyWindowInsets(findViewById(R.id.container));

    privacyPolicyBtn.setText(R.string.privacy_policy);
    privacyPolicyBtn.setOnClickListener(
        view -> LegalActivity.show(this, LegalActivity.PRIVACY_POLICY));
    TextView termsBtn = findViewById(R.id.terms_of_service_button);
    termsBtn.setOnClickListener(view -> LegalActivity.show(this, LegalActivity.TERMS_OF_SERVICE));

    findViewById(R.id.signup_button).setOnClickListener(view -> createProfile());

    findViewById(R.id.scan_qr_button)
        .setOnClickListener(
            (v) -> {
              new IntentIntegrator(this)
                  .setCaptureActivity(RegistrationQrActivity.class)
                  .initiateScan();
            });
  }

  private void updateProvider() {
    if (TextUtils.isEmpty(providerHost)) {
      providerText.setVisibility(View.GONE);
    } else {
      providerText.setVisibility(View.VISIBLE);
      providerText.setText(getString(R.string.relay_login_hint, providerHost));
    }

    if (parsedQrData != null) {
      if (isContactInvitation) {
        String name = dcContext.getContact(parsedQrData.getId()).getDisplayName();
        invitationText.setText(this.getString(R.string.instant_onboarding_contact_info, name));
        invitationText.setVisibility(View.VISIBLE);
      } else if (isJoinInvitation) {
        String groupName = parsedQrData.getText1();
        invitationText.setText(this.getString(R.string.instant_onboarding_group_info, groupName));
        invitationText.setVisibility(View.VISIBLE);
      }
    }
  }

  private void setAvatarPlaceholder() {
    avatar.setImageDrawable(
        new ResourceContactPhoto(R.drawable.ic_camera_alt_48)
            .asDrawable(this, getResources().getColor(R.color.grey_400)));
  }

  private void initializeProfile() {
    File avatarFile = AvatarHelper.getSelfAvatarFile(this);
    if (avatarFile.exists() && avatarFile.length() > 0) {
      imageLoaded = true;
      GlideApp.with(this).load(avatarFile).circleCrop().into(avatar);
    } else {
      imageLoaded = false;
      setAvatarPlaceholder();
    }
    avatar.setOnClickListener(
        view ->
            new AvatarSelector(
                    this,
                    LoaderManager.getInstance(this),
                    new AvatarSelectedListener(),
                    imageLoaded)
                .show(this, avatar));

    name.setText(DcHelper.get(this, DcHelper.CONFIG_DISPLAY_NAME));
    updateToProfileMode();
  }

  private void registerForEvents() {
    dcContext = DcHelper.getContext(this);
    DcEventCenter eventCenter = DcHelper.getEventCenter(this);
    eventCenter.addObserver(DcContext.DC_EVENT_CONFIGURE_PROGRESS, this);
  }

  @Override
  public void handleEvent(@NonNull DcEvent event) {
    int eventId = event.getId();

    if (eventId == DcContext.DC_EVENT_CONFIGURE_PROGRESS) {
      long progress = event.getData1Int();
      progressUpdate((int) progress);
    }
  }

  private void progressUpdate(int progress) {
    int percent = progress / 10;
    if (progressDialog != null) {
      progressDialog.setMessage(
          getResources().getString(R.string.one_moment) + String.format(" %d%%", percent));
    }
  }

  private void progressError(String data2) {
    if (progressDialog != null) {
      try {
        progressDialog.dismiss();
      } catch (IllegalArgumentException e) {
        // see https://stackoverflow.com/a/5102572/4557005
        Log.w(TAG, e);
      }
    }
    WelcomeActivity.maybeShowConfigurationError(this, data2);
  }

  private void progressSuccess() {
    if (progressDialog != null) {
      progressDialog.dismiss();
    }

    Intent intent = new Intent(getApplicationContext(), ConversationListActivity.class);
    intent.putExtra(ConversationListActivity.FROM_WELCOME, true);
    if (isContactInvitation || isJoinInvitation) {
      intent.putExtra(ConversationListActivity.FROM_WELCOME_RAW_QR, inviteQr);
    }

    startActivity(intent);
    finishAffinity();
  }

  private void createProfile() {
    if (TextUtils.isEmpty(this.name.getText())) {
      Toast.makeText(this, R.string.please_enter_name, Toast.LENGTH_LONG).show();
      return;
    }
    final String name = this.name.getText().toString();

    executor.execute(
        () -> {
          Context context = InstantOnboardingActivity.this;
          DcHelper.set(context, DcHelper.CONFIG_DISPLAY_NAME, name);

          boolean result = true;
          if (avatarChanged) {
            try {
              AvatarHelper.setSelfAvatar(InstantOnboardingActivity.this, avatarBmp);
              Prefs.setProfileAvatarId(
                  InstantOnboardingActivity.this, new SecureRandom().nextInt());
            } catch (IOException e) {
              Log.w(TAG, e);
              result = false;
            }
          }

          boolean finalResult = result;
          runOnUiThread(
              () -> {
                if (finalResult) {
                  attachmentManager.cleanup();
                  startQrAccountCreation();
                } else {
                  Toast.makeText(InstantOnboardingActivity.this, R.string.error, Toast.LENGTH_LONG)
                      .show();
                }
              });
        });
  }

  private void confirmProfileSetup(String rawQr) {
    final ProfileSetupQr qr;
    try {
      qr = ProfileSetupQr.parse(rawQr);
    } catch (ProfileSetupQr.InvalidQrException e) {
      showMessage(getString(R.string.profile_qr_invalid, e.getMessage()));
      return;
    }

    // a key that cannot be used is rejected before anything is set up:
    // once imported, the key of a profile cannot be replaced
    if (qr.armoredKey != null) {
      String keyProblem = KeyImportHelper.getKeyProblem(this, qr.armoredKey);
      if (keyProblem != null) {
        showMessage(keyProblem);
        return;
      }
    }

    final SolanaKeypair wallet;
    try {
      wallet = qr.walletSecret == null ? null : WalletImport.parse(qr.walletSecret).get(0).keypair;
    } catch (IllegalArgumentException e) {
      // the reason is not shown as it may contain parts of the secret
      showMessage(
          getString(R.string.profile_qr_invalid, getString(R.string.payments_import_invalid)));
      return;
    }

    String automatic = getString(R.string.automatic);
    String message =
        getString(
            R.string.profile_qr_confirm,
            qr.getDisplayName(),
            qr.addr,
            formatServer(qr.imapServer, qr.imapPort, automatic),
            formatServer(qr.smtpServer, qr.smtpPort, automatic),
            getString(
                qr.armoredKey != null
                    ? R.string.profile_qr_key_included
                    : R.string.profile_qr_key_generated));
    if (wallet != null) {
      message +=
          "\n"
              + getString(
                  R.string.profile_qr_wallet,
                  wallet.getPublicKey().toBase58(),
                  getString(
                      qr.walletOnMainnet
                          ? R.string.payments_network_mainnet
                          : R.string.payments_network_devnet));
    }
    new AlertDialog.Builder(this)
        .setTitle(R.string.profile_qr_title)
        .setMessage(message)
        .setPositiveButton(R.string.ok, (dialog, which) -> startProfileSetup(qr, wallet))
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private static String formatServer(
      @Nullable String server, @Nullable Integer port, String automatic) {
    if (server == null) {
      return automatic;
    }
    return port == null ? server : server + ":" + port;
  }

  private void showMessage(String message) {
    new AlertDialog.Builder(this).setMessage(message).setPositiveButton(R.string.ok, null).show();
  }

  /** Sets up name, key and server of the new profile as given by a scanned profile QR code. */
  private void startProfileSetup(ProfileSetupQr qr, @Nullable SolanaKeypair wallet) {
    final String displayName = qr.getDisplayName();
    if (!displayName.isEmpty()) {
      // also shown in the form as it is saved from there in onPause()
      name.setText(displayName);
    }

    showConfigureProgressDialog();

    final Context appContext = getApplicationContext();
    final Rpc rpc = DcHelper.getRpc(this);
    final int accountId = dcContext.getAccountId();
    new Thread(
            () -> {
              try {
                if (!displayName.isEmpty()) {
                  DcHelper.set(appContext, DcHelper.CONFIG_DISPLAY_NAME, displayName);
                }

                // The key has to be imported before logging in as otherwise a key may be generated.
                // If a previous attempt already imported the key and then failed to log in
                // (e.g. no network), the import is skipped: a second import is refused by the core.
                if (qr.armoredKey != null && !KeyImportHelper.hasKey(appContext)) {
                  KeyImportHelper.importKey(appContext, rpc, accountId, qr.armoredKey);
                }

                // An existing wallet is never replaced, e.g. if a previous attempt failed later.
                if (wallet != null && WalletStore.setKeypair(dcContext, wallet, false)) {
                  WalletStore.setNetwork(
                      dcContext,
                      qr.walletOnMainnet
                          ? WalletStore.Network.MAINNET
                          : WalletStore.Network.DEVNET);
                }

                EnteredLoginParam param = new EnteredLoginParam();
                param.addr = qr.addr;
                param.password = qr.password;
                param.imapServer = qr.imapServer;
                param.imapPort = qr.imapPort;
                param.imapSecurity = qr.imapSecurity;
                param.smtpServer = qr.smtpServer;
                param.smtpPort = qr.smtpPort;
                param.smtpSecurity = qr.smtpSecurity;
                rpc.addOrUpdateTransport(accountId, param);

                DcHelper.getEventCenter(this).endCaptureNextError();
                Util.runOnMain(this::progressSuccess);
              } catch (Exception e) {
                Log.w(TAG, "Profile setup failed: " + e.getClass().getSimpleName());
                DcHelper.getEventCenter(this).endCaptureNextError();
                if (!cancelled) {
                  Util.runOnMain(() -> progressError(e.getMessage()));
                }
              }
            })
        .start();
  }

  private void showConfigureProgressDialog() {
    if (progressDialog != null) {
      progressDialog.dismiss();
      progressDialog = null;
    }

    cancelled = false;

    progressDialog = new ProgressDialog(this);
    progressDialog.setMessage(getResources().getString(R.string.one_moment));
    progressDialog.setCanceledOnTouchOutside(false);
    progressDialog.setCancelable(false);
    progressDialog.setButton(
        DialogInterface.BUTTON_NEGATIVE,
        getResources().getString(android.R.string.cancel),
        (dialog, which) -> {
          cancelled = true;
          dcContext.stopOngoingProcess();
        });
    progressDialog.show();

    DcHelper.getEventCenter(this).captureNextError();
  }

  private void startQrAccountCreation() {
    showConfigureProgressDialog();

    String qrCode = TextUtils.isEmpty(providerQrData) ? inviteQr : providerQrData;
    new Thread(
            () -> {
              Rpc rpc = DcHelper.getRpc(this);
              try {
                rpc.initTransports(dcContext.getAccountId(), qrCode);
                DcHelper.getEventCenter(this).endCaptureNextError();
                progressSuccess();
              } catch (RpcException e) {
                DcHelper.getEventCenter(this).endCaptureNextError();
                if (!cancelled) {
                  Util.runOnMain(() -> progressError(e.getMessage()));
                }
              }
            })
        .start();
  }

  private class AvatarSelectedListener implements AvatarSelector.AttachmentClickedListener {
    @Override
    public void onClick(int type) {
      switch (type) {
        case AvatarSelector.ADD_GALLERY:
          AttachmentManager.selectImage(InstantOnboardingActivity.this, REQUEST_CODE_AVATAR);
          break;
        case AvatarSelector.REMOVE_PHOTO:
          avatarBmp = null;
          imageLoaded = false;
          avatarChanged = true;
          setAvatarPlaceholder();
          break;
        case AvatarSelector.TAKE_PHOTO:
          attachmentManager.capturePhoto(InstantOnboardingActivity.this, REQUEST_CODE_AVATAR);
          break;
      }
    }

    @Override
    public void onQuickAttachment(Uri inputFile) {
      onFileSelected(inputFile);
    }
  }
}
