package app.plantcare.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private data class Step(val text: String, val linkLabel: String? = null, val url: String? = null)
private data class Section(val title: String, val body: String)

/** The how-to guides opened by the ? icons in Settings. */
enum class Guide(
    val title: String,
    private val intro: String,
    private val steps: List<Step>,
    private val sections: List<Section>,
) {
    GEMINI(
        "Get a Gemini key",
        "A key lets the app ask Google's Gemini to suggest care for a new plant. Gemini has a free tier, so this can cost nothing. It takes about 5 minutes.",
        listOf(
            Step("Open Google AI Studio and sign in with your Google account. Accept the terms if asked.", "Open AI Studio", "https://aistudio.google.com/apikey"),
            Step("Tap Create API key. If it asks for a project, pick the one it offers or create a new one."),
            Step("Copy the key."),
            Step("Come back here, choose Gemini, and paste it into Gemini API key. It's saved as you type."),
            Step("Add a plant and tap Suggest care with Gemini. A new key can take a minute to start working."),
        ),
        listOf(
            Section("Keeping it free", "Don't turn on billing for the key's Google project. Without billing it can't charge you; if you reach the free limit, suggestions stop until it resets."),
            Section("Who can use it", "Google requires Gemini API users to be 18 or over. In the EU, UK and Switzerland, Google's terms call for a project with billing turned on."),
            Section("Privacy", "On the free tier, Google may use what's sent to improve its products, and people may review it. See \"What gets sent\" below."),
            WHAT_IS_SENT,
            Section("If it doesn't work", "\"Key was rejected\": copy the whole key again.\n\"Busy\": Google's free models are overloaded at times; wait a minute.\n\"Limit reached\": try again later, or use Claude."),
        ),
    ),
    CLAUDE(
        "Get a Claude key",
        "A key lets the app ask Anthropic's Claude to suggest care for a new plant. It's pay-as-you-go: you buy credits first, and each suggestion costs a small fraction of a cent.",
        listOf(
            Step("Open the Claude Console and sign in or create an account. This is separate from the Claude chat app.", "Open Claude Console", "https://platform.claude.com"),
            Step("On the Billing page, tap Buy credits and add a small amount.", "Open Billing", "https://platform.claude.com/settings/billing"),
            Step("On the API keys page, tap Create key. If it offers other ways to connect, choose Continue with an API key or Somewhere else. Name it \"Plant Care\".", "Open API keys", "https://platform.claude.com/keys/api-keys"),
            Step("Copy the key. It's shown only once."),
            Step("Come back here, choose Claude, and paste it into Claude API key. It's saved as you type."),
        ),
        listOf(
            Section("Controlling cost", "You can only spend the credits you've bought. Leave auto-reload off on the Billing page so it can't buy more by itself."),
            WHAT_IS_SENT,
            Section("If it doesn't work", "\"Key was rejected\": copy the whole key again, or create a new one.\nA message about credits or billing: add credits on the Billing page."),
        ),
    ),
    GOOGLE(
        "Back up to Google",
        "Optional. The app keeps a copy of your plants in your own Google account, so you can get them back on a new phone. Everything still works without it.",
        listOf(
            Step("Tap Connect Google."),
            Step("Choose the Google account to keep the backup in."),
            Step("Google asks whether Plant Care may use the Drive files it creates. Tap Allow or Continue. If there's a box for Drive, tick it."),
            Step("Wait for \"Backed up to Google\". From then on, changes are backed up automatically when you're online."),
            Step("To see the backup, open Google Drive and look for the \"Plant Care Backup\" folder. It holds a spreadsheet of your plants, and their photos.", "Open Google Drive", "https://drive.google.com"),
        ),
        listOf(
            Section("What the app can see", "Only the files it created itself. It can't see anything else in your Drive or your other spreadsheets. The backup is private to your account."),
            Section("It's a one-way copy", "Your phone holds the real list. Changes you make in the spreadsheet don't appear in the app, and the next backup replaces them. To use an edited spreadsheet, restore it before changing anything in the app."),
            Section("Moving to a new phone", "Install the app, tap Connect Google, choose the same account, then Restore."),
            Section("Using two phones", "This isn't a way to share plants between phones. If two phones use one backup, the app stops and asks which copy to keep."),
            Section("Turning it off", "Tap Turn off in Settings. Your backup stays in Drive until you delete it. To remove the app's permission too, use your Google Account's connections page: myaccount.google.com/connections."),
            Section("If it doesn't work", "\"Sign in again\": tap Back up now.\n\"Storage is full\": free some space in your Google account, or turn off Include photos.\n\"Isn't set up for this copy of the app\": this copy was built without Google sign-in. Use Save backup file instead."),
        ),
    ),
    FILES(
        "Backup files and importing",
        "Save everything to a file you control, or bring in plants you already track in a spreadsheet. No account needed.",
        listOf(
            Step("To back up, tap Save backup file and choose where to keep it. Somewhere off this phone is safest, such as a cloud drive or your computer."),
            Step("To restore, tap Open a file and choose the .zip. If you already have plants here, you'll be asked whether to add to them or replace them."),
        ),
        listOf(
            Section("What's in the file", "A .zip with your plants, room order and photos, plus a plants.csv you can open in any spreadsheet. API keys are never included."),
            Section("Importing a spreadsheet", "Save it as CSV first. In Google Sheets: File > Download > Comma-separated values. In Excel: Save As > CSV. Then tap Open a file and choose it."),
            Section("Columns it understands", "The first row must hold column names. Only Plant is required; order doesn't matter:\n• Plant\n• Room\n• Last watered\n• Water instructions\n• Water interval\n• Fertilizer instructions\n• Last fertilized\n• Fertilizer interval\nIntervals are in days. Plants with a name and room you already have are skipped."),
            Section("Dates", "2026-03-04 always works. For dates like 3/4/2026, the app works out the order from the file, or uses your phone's region. Check one or two after importing."),
        ),
    );

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun Content(onClose: () -> Unit) {
        val links = LocalUriHandler.current
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close guide") } },
            )
        }) { padding ->
            Column(
                Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(intro, style = MaterialTheme.typography.bodyLarge)
                steps.forEachIndexed { i, s ->
                    Row(Modifier.fillMaxWidth()) {
                        Text("${i + 1}.", Modifier.width(28.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(s.text, style = MaterialTheme.typography.bodyLarge)
                            if (s.url != null) {
                                TextButton(onClick = { runCatching { links.openUri(s.url) } }, contentPadding = PaddingValues(0.dp)) {
                                    Text(s.linkLabel ?: s.url)
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                sections.forEach { s ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(s.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(s.body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.size(16.dp))
            }
        }
    }
}

private val WHAT_IS_SENT get() = Section(
    "What gets sent",
    "Only when you ask for a suggestion: the new plant's name, room and pot details, its photo if you added one while adding it, and the names and care details of up to four of your plants as examples of your style. Photos of your other plants are never sent. Your key is stored encrypted on this phone and goes only to the company that issued it.",
)

/** A small ? that opens [guide]. The guide stays open if you leave to copy a key and come back. */
@Composable
fun HelpButton(guide: Guide) {
    var open by rememberSaveable(guide) { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(
            Icons.AutoMirrored.Outlined.HelpOutline,
            "How to: ${guide.title}",
            Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
    if (open) {
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            guide.Content { open = false }
        }
    }
}
