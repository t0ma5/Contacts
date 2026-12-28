package contacts.app

import android.app.Application
import android.app.job.JobParameters
import android.app.job.JobService
import contacts.app.data.Backup
import contacts.app.data.Deleting
import contacts.app.data.Files
import contacts.app.data.Home
import contacts.app.data.Keeping
import contacts.app.data.Lock
import contacts.app.data.People
import contacts.app.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ContactsApp : Application() {
    // Work that goes on when a screen is left or the phone is rotated
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var settings: Settings
        private set
    lateinit var people: People
        private set
    lateinit var keeping: Keeping
        private set
    lateinit var lock: Lock
        private set
    lateinit var home: Home
        private set
    lateinit var files: Files
        private set
    lateinit var deleting: Deleting
        private set
    lateinit var backup: Backup
        private set

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        people = People(this, scope, settings)
        keeping = Keeping(this, settings)
        lock = Lock(this, settings)
        home = Home(this)
        people.onRead = { rows -> scope.launch { home.refresh(rows.map { it.person }) } }
        files = Files(this, scope, people, keeping, settings)
        deleting = Deleting(this, scope, people, files, keeping)
        backup = Backup(this, settings, files)
        scope.launch(Dispatchers.IO) { files.tidy() }
        scope.launch {
            withContext(Dispatchers.IO) { keeping.tidy() }
            keeping.read()
        }
        backup.plan()
    }
}

// Android starts this once a day
class BackupJob : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as ContactsApp
        job = app.scope.launch {
            app.backup.run()
            jobFinished(params, false)
        }
        return true
    }

    // Android needs the phone for something else: try again later
    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }
}
