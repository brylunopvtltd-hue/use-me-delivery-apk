package lk.useme.superapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val UseMeColors = lightColorScheme(
    primary = Color(0xFF087EF2),
    secondary = Color(0xFF20B95A),
    background = Color(0xFFF5F8FC),
    surface = Color(0xFFFFFFFF)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = UseMeColors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    UseMeApp()
                }
            }
        }
    }
}

@Composable
private fun UseMeApp() {
    val context = LocalContext.current
    var signedInUser by remember { mutableStateOf<SignedInUser?>(null) }
    var restoringSession by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        try {
            signedInUser = AuthRepository.restoreSession(context)
        } finally {
            restoringSession = false
        }
    }

    val signOut: () -> Unit = {
        SessionStore.clear(context)
        signedInUser = null
    }

    LaunchedEffect(signedInUser?.refreshToken) {
        val activeUser = signedInUser ?: return@LaunchedEffect
        while (true) {
            delay(45 * 60 * 1000L)
            var refreshedUser: SignedInUser? = null
            var attempts = 0
            while (refreshedUser == null && attempts < 5) {
                if (attempts > 0) delay(5 * 60 * 1000L)
                try {
                    refreshedUser = AuthRepository.refreshSession(context, activeUser.refreshToken)
                } catch (_: Exception) {
                    attempts += 1
                }
            }
            if (refreshedUser == null) {
                SessionStore.clear(context)
                signedInUser = null
                break
            }
            signedInUser = refreshedUser
        }
    }

    if (restoringSession) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
            Text("Securely restoring your USE ME session…")
        }
    } else if (signedInUser == null) {
        SignInScreen(
            onSignedIn = { user ->
                SessionStore.save(context, user.refreshToken)
                signedInUser = user
            }
        )
    } else {
        val user = signedInUser!!
        if (user.role == "owner") {
            OwnerWorkspace(user = user, onSignOut = signOut)
        } else {
            RolePortalDashboard(user = user, onSignOut = signOut)
        }
    }
}

@Composable
private fun OwnerWorkspace(user: SignedInUser, onSignOut: () -> Unit) {
    var selectedPortal by remember { mutableStateOf<String?>(null) }
    var showCommissionSettings by remember { mutableStateOf(false) }
    var showOwnerFinance by remember { mutableStateOf(false) }
    if (showOwnerFinance) {
        OwnerFinanceScreen(user = user, onBack = { showOwnerFinance = false })
    } else if (showCommissionSettings) {
        CommissionSettingsScreen(user = user, onBack = { showCommissionSettings = false })
    } else if (selectedPortal == null) {
        OwnerDashboard(
            user = user,
            onSignOut = onSignOut,
            onOpenPortal = { selectedPortal = it },
            onOpenCommissionSettings = { showCommissionSettings = true },
            onOpenFinance = { showOwnerFinance = true }
        )
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { selectedPortal = null }) { Text("← Owner workspace") }
                TextButton(onClick = onSignOut) { Text("Sign out") }
            }
            Box(modifier = Modifier.weight(1f)) {
                RolePortalDashboard(
                    user = user.copy(role = selectedPortal!!),
                    onSignOut = onSignOut
                )
            }
        }
    }
}

@Composable
private fun SignInScreen(onSignedIn: (SignedInUser) -> Unit) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var showSignUp by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    if (showSignUp) {
        TeamSignupScreen(
            onBack = { showSignUp = false },
            onComplete = { result ->
                showSignUp = false
                message = result
            }
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_useme_mark),
            contentDescription = "USE ME logo",
            modifier = Modifier.size(116.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "USE ME",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Business Operations",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(28.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "Owner & Team Sign in",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Use the email address and password assigned to your USE ME account.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(20.dp))

                OutlinedTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        message = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Email address") },
                    singleLine = true,
                    enabled = !isLoading,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        message = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Password") },
                    singleLine = true,
                    enabled = !isLoading,
                    visualTransformation = PasswordVisualTransformation()
                )
                Spacer(modifier = Modifier.height(18.dp))
                Button(
                    onClick = {
                        isLoading = true
                        message = null
                        scope.launch {
                            try {
                                val user = AuthRepository.signIn(email, password)
                                password = ""
                                onSignedIn(user)
                            } catch (error: Exception) {
                                message = error.message ?: "Unable to sign in. Please try again."
                            } finally {
                                isLoading = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isLoading && email.contains("@") && password.isNotBlank()
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.height(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Continue securely")
                    }
                }
                if (message != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = message!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                TextButton(
                    onClick = {
                        isLoading = true
                        message = null
                        scope.launch {
                            try {
                                AuthRepository.sendPasswordReset(email)
                                message = "If this account exists, a password reset email has been requested. Check your inbox and spam folder."
                            } catch (error: Exception) {
                                message = error.message ?: "Unable to request a password reset."
                            } finally {
                                isLoading = false
                            }
                        }
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    enabled = !isLoading && email.contains("@")
                ) {
                    Text("Forgot password? Send reset email")
                }
                TextButton(
                    onClick = { showSignUp = true; message = null },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    enabled = !isLoading
                ) {
                    Text("Create a team account")
                }
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        Text(
            text = "Private business workspace • Sri Lanka",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TeamSignupScreen(
    onBack: () -> Unit,
    onComplete: (String) -> Unit
) {
    var fullName by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var selectedRole by remember { mutableStateOf("reseller") }
    var roleMenuExpanded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val roles = listOf("shop_owner", "reseller", "staff", "rider")

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_useme_mark),
            contentDescription = "USE ME logo",
            modifier = Modifier.size(88.dp)
        )
        Text("Request a team account", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Your requested role is only a preference. Your account stays inactive until the USE ME Owner approves it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(fullName, { fullName = it }, label = { Text("Full name") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !loading)
                OutlinedTextField(phone, { phone = it }, label = { Text("Phone number") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !loading, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                OutlinedTextField(email, { email = it }, label = { Text("Email address") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !loading, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                Text("Requested portal role", style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { roleMenuExpanded = true }, enabled = !loading) {
                    Text(selectedRole.replace("_", " "))
                }
                DropdownMenu(expanded = roleMenuExpanded, onDismissRequest = { roleMenuExpanded = false }) {
                    roles.forEach { role ->
                        DropdownMenuItem(
                            text = { Text(role.replace("_", " ")) },
                            onClick = { selectedRole = role; roleMenuExpanded = false }
                        )
                    }
                }
                OutlinedTextField(password, { password = it }, label = { Text("Password (8+ characters)") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !loading, visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(confirmPassword, { confirmPassword = it }, label = { Text("Confirm password") }, modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !loading, visualTransformation = PasswordVisualTransformation())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Button(
                    onClick = {
                        if (password != confirmPassword) {
                            error = "The passwords do not match."
                        } else {
                            loading = true
                            error = null
                            scope.launch {
                                try {
                                    AuthRepository.signUp(fullName, phone, email, password, selectedRole)
                                    password = ""
                                    confirmPassword = ""
                                    onComplete("Account request submitted. Check your email if confirmation is required. Your account will remain inactive until the Owner approves the requested role.")
                                } catch (e: Exception) {
                                    error = e.message ?: "Unable to submit the account request."
                                } finally {
                                    loading = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loading && fullName.isNotBlank() && email.contains("@") && password.length >= 8 && confirmPassword.isNotBlank()
                ) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Submit account request")
                }
            }
        }
        TextButton(onClick = onBack, enabled = !loading) { Text("Back to sign in") }
    }
}

@Composable
private fun OwnerDashboard(user: SignedInUser, onSignOut: () -> Unit, onOpenPortal: (String) -> Unit, onOpenCommissionSettings: () -> Unit, onOpenFinance: () -> Unit) {
    var overview by remember { mutableStateOf<OwnerOverview?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(user.accessToken, refreshKey) {
        isLoading = true
        errorMessage = null
        try {
            overview = DashboardRepository.loadOwnerOverview(user.accessToken)
        } catch (error: Exception) {
            errorMessage = error.message ?: "Unable to load the live overview."
        } finally {
            isLoading = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_useme_mark),
                contentDescription = "USE ME logo",
                modifier = Modifier.size(52.dp)
            )
            Column {
                Text("USE ME", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                Text("Owner Workspace", style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = onSignOut) { Text("Sign out") }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text("Executive overview", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Live counts from your authenticated Supabase session. Row-level security remains active.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "Owner account: verified",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Business records", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(
                onClick = { refreshKey += 1 },
                enabled = !isLoading
            ) { Text("Refresh") }
        }

        if (isLoading) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator()
                Spacer(modifier = Modifier.padding(6.dp))
                Text("Loading live data…")
            }
        }

        if (errorMessage != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Text(
                    text = errorMessage!!,
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }

        overview?.let { data ->
            MetricCard("Orders", data.orders.toString(), "All orders visible to Owner")
            MetricCard("Shops", data.shops.toString(), "Shop records visible to Owner")
            MetricCard("Products", data.products.toString(), "Product records visible to Owner")
            MetricCard("People", data.people.toString(), "Profiles visible to Owner")
            MetricCard("Delivery jobs", data.deliveryJobs.toString(), "Delivery records visible to Owner")

            if (
                data.orders == 0 && data.shops == 0 && data.products == 0 &&
                data.people <= 1 && data.deliveryJobs == 0
            ) {
                Text(
                    "The current project has no operational sample records. This screen does not create demo data.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        OwnerPortalShortcuts(onOpenPortal = onOpenPortal)

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("Commission & settlements", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(4.dp))
                Text("Review the draft commission rates and weekly settlement rules.", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(10.dp))
                Button(onClick = onOpenCommissionSettings, modifier = Modifier.fillMaxWidth()) {
                    Text("Open draft configuration")
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("Owner Finance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(4.dp))
                Text("View delivered-order allocations, reseller commissions, platform fees, shop proceeds and weekly settlement batches.", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(10.dp))
                Button(onClick = onOpenFinance, modifier = Modifier.fillMaxWidth()) {
                    Text("Open Finance Dashboard")
                }
            }
        }

        OwnerTeamSection(user = user)
        OwnerOperationsSection(user = user)

        Text(
            "Next modules: Orders • Shops • Products • People & Permissions • Finance • Delivery • Reports",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "This is the first live Owner overview; detailed management modules are still under development.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MetricCard(title: String, value: String, description: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun RolePortalPlaceholder(user: SignedInUser, onSignOut: () -> Unit) {
    val portalName = when (user.role) {
        "shop_owner" -> "Shop Owner Portal"
        "reseller" -> "Reseller Portal"
        "staff" -> "Staff Portal"
        "rider" -> "Delivery Rider Portal"
        else -> "Workspace"
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_useme_mark),
            contentDescription = "USE ME logo",
            modifier = Modifier.size(112.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text("USE ME", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.ExtraBold)
        Spacer(modifier = Modifier.height(12.dp))
        Text(portalName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "Your account is authenticated and its active role has been verified. This portal's operational modules are being built next.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(20.dp))
        TextButton(onClick = onSignOut) { Text("Sign out") }
    }
}


@Composable
private fun OwnerTeamSection(user: SignedInUser) {
    var members by remember { mutableStateOf<List<TeamMember>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busyMemberId by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(user.accessToken, refresh) {
        loading = true
        error = null
        try {
            members = OwnerTeamRepository.load(user.accessToken)
        } catch (e: Exception) {
            error = e.message ?: "Unable to load team accounts."
        } finally {
            loading = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Users & permissions", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = { refresh += 1 }, enabled = !loading) { Text("Refresh") }
        }
        Text(
            "Review team accounts and assign their approved portal role. New signups stay inactive until Owner approval.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp))
                Text("  Loading team accounts…")
            }
        }
        error?.let { message ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(message, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        notice?.let { message ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Text(message, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        if (!loading && error == null && members.isEmpty()) {
            Text("No team accounts are available.")
        }
        members.forEach { member ->
            TeamMemberCard(
                member = member,
                currentUserId = user.userId,
                busy = busyMemberId == member.id,
                onApprove = { role ->
                    busyMemberId = member.id
                    error = null
                    scope.launch {
                        try {
                            OwnerTeamRepository.approve(member.id, role, user.accessToken)
                            notice = "Account access updated. The team member must sign in again to refresh their permissions."
                            refresh += 1
                        } catch (e: Exception) {
                            error = e.message ?: "Could not update this team account."
                        } finally {
                            busyMemberId = null
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun TeamMemberCard(
    member: TeamMember,
    currentUserId: String,
    busy: Boolean,
    onApprove: (String) -> Unit
) {
    var selectedRole by remember(member.id, member.role) {
        mutableStateOf(member.requestedRole.takeIf { it in OwnerTeamRepository.TEAM_ROLES } ?: member.role.takeIf { it in OwnerTeamRepository.TEAM_ROLES } ?: "reseller")
    }
    var roleMenuExpanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                member.fullName.ifBlank { "USE ME team account" },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (member.phone.isNotBlank()) {
                Text(member.phone, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                "Role: " + member.role.replace("_", " ") +
                    " • " + if (member.isActive) "ACTIVE" else "PENDING",
                style = MaterialTheme.typography.labelMedium,
                color = if (member.isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            if (member.requestedRole.isNotBlank()) {
                Text(
                    "Requested: " + member.requestedRole.replace("_", " "),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (member.id == currentUserId) {
                Text("Current Owner account", style = MaterialTheme.typography.bodySmall)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { roleMenuExpanded = true }, enabled = !busy) {
                        Text("Choose role: " + selectedRole.replace("_", " "))
                    }
                    DropdownMenu(
                        expanded = roleMenuExpanded,
                        onDismissRequest = { roleMenuExpanded = false }
                    ) {
                        OwnerTeamRepository.TEAM_ROLES.forEach { role ->
                            DropdownMenuItem(
                                text = { Text(role.replace("_", " ")) },
                                onClick = {
                                    selectedRole = role
                                    roleMenuExpanded = false
                                }
                            )
                        }
                    }
                }
                Button(
                    onClick = { onApprove(selectedRole) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(if (member.isActive) "Save role & access" else "Approve account")
                }
            }
        }
    }
}


@Composable
private fun OwnerPortalShortcuts(onOpenPortal: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("All role workspaces", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(
            "Owner can open and operate each team workflow without signing out.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        listOf(
            "Shop Owner workspace" to "shop_owner",
            "Reseller workspace" to "reseller",
            "Staff workspace" to "staff",
            "Rider workspace" to "rider"
        ).forEach { (label, role) ->
            Button(onClick = { onOpenPortal(role) }, modifier = Modifier.fillMaxWidth()) {
                Text("Open $label")
            }
        }
    }
}


@Composable
private fun OwnerOperationsSection(user: SignedInUser) {
    var shops by remember { mutableStateOf<List<ManagedShop>>(emptyList()) }
    var products by remember { mutableStateOf<List<ManagedProduct>>(emptyList()) }
    var auditEvents by remember { mutableStateOf<List<AuditEvent>>(emptyList()) }
    var orders by remember { mutableStateOf<List<ManagedOrder>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(user.accessToken, refresh) {
        loading = true
        error = null
        try {
            shops = OwnerManagementRepository.loadShops(user.accessToken)
            products = OwnerManagementRepository.loadProducts(user.accessToken)
            auditEvents = OwnerManagementRepository.loadAuditEvents(user.accessToken)
            orders = OwnerManagementRepository.loadOrders(user.accessToken)
        } catch (e: Exception) {
            error = e.message ?: "Unable to load Owner operations."
        } finally {
            loading = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Shops & orders", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = { refresh += 1 }, enabled = !loading) { Text("Refresh") }
        }
        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp))
                Text("  Loading all shops and orders…")
            }
        }
        error?.let { message ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(message, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        notice?.let { message ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Text(message, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }

        Text("Shop approvals (${shops.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (!loading && error == null && shops.isEmpty()) {
            Text("No shops have been registered yet.")
        }
        shops.forEach { shop ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(shop.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Shop Owner: " + shop.ownerName)
                    if (shop.phone.isNotBlank()) Text(shop.phone)
                    if (shop.address.isNotBlank()) Text(shop.address, style = MaterialTheme.typography.bodySmall)
                    Text("Status: " + shop.status.uppercase(), color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (shop.status != "approved") {
                            TextButton(
                                onClick = {
                                    busyId = shop.id
                                    error = null
                                    scope.launch {
                                        try {
                                            OwnerManagementRepository.setShopStatus(shop.id, "approved", user.accessToken)
                                            notice = shop.name + " approved."
                                            refresh += 1
                                        } catch (e: Exception) {
                                            error = e.message ?: "Could not approve this shop."
                                        } finally { busyId = null }
                                    }
                                },
                                enabled = busyId == null
                            ) { Text(if (shop.status == "suspended") "Reactivate" else "Approve") }
                        }
                        if (shop.status == "approved") {
                            TextButton(
                                onClick = {
                                    busyId = shop.id
                                    error = null
                                    scope.launch {
                                        try {
                                            OwnerManagementRepository.setShopStatus(shop.id, "suspended", user.accessToken)
                                            notice = shop.name + " suspended."
                                            refresh += 1
                                        } catch (e: Exception) {
                                            error = e.message ?: "Could not suspend this shop."
                                        } finally { busyId = null }
                                    }
                                },
                                enabled = busyId == null
                            ) { Text("Suspend") }
                        }
                    }
                }
            }
        }

        Text("Product & stock control (${products.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (!loading && products.isEmpty() && error == null) {
            Text("No products have been added yet.")
        }
        products.forEach { product ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(product.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(product.shopName.ifBlank { "Shop" })
                    Text("LKR ${product.priceLkr} • Stock ${product.stock} • ${product.status.replace("_", " ").uppercase()}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                busyId = product.id
                                error = null
                                scope.launch {
                                    try {
                                        OwnerManagementRepository.setProductStock(product, product.stock + 1, user.accessToken)
                                        notice = product.name + " stock increased."
                                        refresh += 1
                                    } catch (e: Exception) {
                                        error = e.message ?: "Could not update product stock."
                                    } finally { busyId = null }
                                }
                            },
                            enabled = busyId == null
                        ) { Text("Stock +1") }
                        TextButton(
                            onClick = {
                                busyId = product.id
                                error = null
                                scope.launch {
                                    try {
                                        OwnerManagementRepository.setProductStock(product, (product.stock - 1).coerceAtLeast(0), user.accessToken)
                                        notice = product.name + " stock updated."
                                        refresh += 1
                                    } catch (e: Exception) {
                                        error = e.message ?: "Could not update product stock."
                                    } finally { busyId = null }
                                }
                            },
                            enabled = busyId == null && product.stock > 0
                        ) { Text("Stock −1") }
                        TextButton(
                            onClick = {
                                busyId = product.id
                                error = null
                                scope.launch {
                                    try {
                                        val next = if (product.status == "archived") {
                                            if (product.stock > 0) "active" else "out_of_stock"
                                        } else "archived"
                                        OwnerManagementRepository.setProductStatus(product, next, user.accessToken)
                                        notice = product.name + " status updated."
                                        refresh += 1
                                    } catch (e: Exception) {
                                        error = e.message ?: "Could not update product status."
                                    } finally { busyId = null }
                                }
                            },
                            enabled = busyId == null
                        ) { Text(if (product.status == "archived") "Restore" else "Archive") }
                    }
                }
            }
        }

        Text("Security & audit (${auditEvents.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (!loading && auditEvents.isEmpty() && error == null) {
            Text("No operational audit events have been recorded yet.")
        }
        auditEvents.forEach { event ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        event.action.uppercase() + " • " + event.entityType.replace("_", " "),
                        fontWeight = FontWeight.SemiBold
                    )
                    if (event.detail.isNotBlank()) Text(event.detail, style = MaterialTheme.typography.bodySmall)
                    Text(event.entityId.take(8) + " • " + event.createdAt, style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        Text("Order control (${orders.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (!loading && error == null && orders.isEmpty()) {
            Text("No marketplace orders are available.")
        }
        orders.forEach { order ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(order.orderCode, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(order.shopName.ifBlank { "Shop" })
                    Text(order.customerName + " • " + order.customerPhone)
                    Text(order.deliveryAddress, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Products LKR ${order.subtotalLkr} • Delivery LKR ${order.deliveryFeeLkr} • Commission LKR ${order.commissionLkr}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text("Status: " + order.status.uppercase(), color = MaterialTheme.colorScheme.primary)
                    val next = when (order.status) {
                        "submitted" -> "processing"
                        "processing" -> "ready"
                        "ready" -> "cancelled"
                        else -> null
                    }
                    if (next != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    busyId = order.id
                                    error = null
                                    scope.launch {
                                        try {
                                            OwnerManagementRepository.setOrderStatus(order.id, next, user.accessToken)
                                            notice = order.orderCode + " moved to " + next.uppercase() + "."
                                            refresh += 1
                                        } catch (e: Exception) {
                                            error = e.message ?: "Could not update this order."
                                        } finally { busyId = null }
                                    }
                                },
                                enabled = busyId == null,
                                modifier = Modifier.weight(1f)
                            ) {
                                if (busyId == order.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                else Text(if (next == "cancelled") "Cancel order" else if (next == "ready") "Mark ready" else "Start processing")
                            }
                            if (order.status != "ready") {
                                TextButton(
                                    onClick = {
                                        busyId = order.id
                                        error = null
                                        scope.launch {
                                            try {
                                                OwnerManagementRepository.setOrderStatus(order.id, "cancelled", user.accessToken)
                                                notice = order.orderCode + " cancelled and stock restored."
                                                refresh += 1
                                            } catch (e: Exception) {
                                                error = e.message ?: "Could not cancel this order."
                                            } finally { busyId = null }
                                        }
                                    },
                                    enabled = busyId == null
                                ) { Text("Cancel") }
                            }
                        }
                    }
                }
            }
        }
    }
}
