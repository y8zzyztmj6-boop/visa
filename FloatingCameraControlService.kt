package com.nuts.spacex.service

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.Switch
import android.widget.TextView
import androidx.cardview.widget.CardView
import com.nuts.spacex.R
import com.nuts.spacex.manager.MyAppsManager
import com.nuts.spacex.ui.activity.fake_camera_video.FakeCameraVideoActivity
// import cn.lixiangshijie.libiary_other_hook.manager.VideoHookManager // 跨进程问题，改用广播通信
import java.io.File

class FloatingCameraControlService : Service() {
    
    companion object {
        private const val TAG = "FloatingCameraControl"
        
        fun startService(context: Context, packageName: String, userId: Int) {
            if (!canDrawOverlays(context)) {
                Log.w(TAG, "没有悬浮窗权限")
                return
            }
            
            val intent = Intent(context, FloatingCameraControlService::class.java).apply {
                putExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME, packageName)
                putExtra(FakeCameraVideoActivity.EXTRA_USER_ID, userId)
            }
            context.startService(intent)
        }
        
        fun stopService(context: Context) {
            val intent = Intent(context, FloatingCameraControlService::class.java)
            context.stopService(intent)
        }
        
        private fun canDrawOverlays(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Settings.canDrawOverlays(context)
            } else {
                true
            }
        }
    }
    
    private lateinit var windowManager: WindowManager
    private var floatingView: View? = null
    private var windowParams: WindowManager.LayoutParams? = null
    
    private var targetPackageName: String = ""
    private var targetUserId: Int = -1
    
    // VideoHookManager实例 - 跨进程问题，改用广播通信
    // private val videoHookManager by lazy { VideoHookManager.getInstance() }
    
    // 视图控件
    private lateinit var ivAppIcon: ImageView
    private lateinit var tvAppName: TextView
    private lateinit var tvVideoName: TextView
    private lateinit var tvVideoInfo: TextView
    private lateinit var switchAudio: Switch
    private lateinit var switchVideoProtection: Switch
    private lateinit var btnChangeVideo: TextView
    private lateinit var btnToggleWindow: TextView
    private lateinit var btnClose: ImageView
    
    // 小窗模式相关
    private var isMinimized = false
    private var fullFloatingView: View? = null
    private var miniFloatingView: View? = null
    
    // 音频状态和视频信息更新广播接收器
    private val audioStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                FakeCameraVideoActivity.ACTION_AUDIO_STATE_CHANGED -> {
                    val packageName = intent.getStringExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME)
                    val userId = intent.getIntExtra(FakeCameraVideoActivity.EXTRA_USER_ID, -1)
                    val isMuted = intent.getBooleanExtra(FakeCameraVideoActivity.EXTRA_IS_MUTED, false)
                    
                    if (packageName == targetPackageName && userId == targetUserId) {
                        switchAudio.isChecked = !isMuted // Switch显示的是"开启声音"状态，与静音相反
                    }
                }
                "com.nuts.spacex.UPDATE_FLOATING_VIDEO_INFO" -> {
                    val packageName = intent.getStringExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME)
                    val userId = intent.getIntExtra(FakeCameraVideoActivity.EXTRA_USER_ID, -1)
                    
                    if (packageName == targetPackageName && userId == targetUserId) {
                        Log.d(TAG, "收到视频信息更新广播，刷新悬浮窗显示")
                        updateVideoInfo()
                    }
                }
            }
        }
    }
    
    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        
        // 注册音频状态和视频信息更新广播接收器
        val filter = IntentFilter().apply {
            addAction(FakeCameraVideoActivity.ACTION_AUDIO_STATE_CHANGED)
            addAction("com.nuts.spacex.UPDATE_FLOATING_VIDEO_INFO")
        }
        registerReceiver(audioStateReceiver, filter)
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        targetPackageName = intent?.getStringExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME) ?: ""
        targetUserId = intent?.getIntExtra(FakeCameraVideoActivity.EXTRA_USER_ID, -1) ?: -1
        
        if (targetPackageName.isEmpty() || targetUserId < 0) {
            stopSelf()
            return START_NOT_STICKY
        }
        
        if (fullFloatingView == null) {
            createFloatingView()
            createMiniFloatingView()
        }
        
        updateViewContent()
        
        // 初始化Hook状态
        initializeHookState()
        
        return START_STICKY
    }
    
    override fun onDestroy() {
        super.onDestroy()
        
        // 移除悬浮窗
        floatingView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (e: Exception) {
                Log.e(TAG, "移除悬浮窗失败", e)
            }
        }
        floatingView = null
        
        // 注销广播接收器
        try {
            unregisterReceiver(audioStateReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "注销广播接收器失败", e)
        }
    }
    
    override fun onBind(intent: Intent?): IBinder? = null
    
    private fun createFloatingView() {
        fullFloatingView = LayoutInflater.from(this).inflate(R.layout.floating_camera_control, null)
        floatingView = fullFloatingView
        
        initViews()
        setupClickListeners()
        setupDragListener()
        
        // 设置窗口参数
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        
        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 100
        }
        
        try {
            windowManager.addView(floatingView, windowParams)
        } catch (e: Exception) {
            Log.e(TAG, "添加悬浮窗失败", e)
            stopSelf()
        }
    }
    
    private fun createMiniFloatingView() {
        miniFloatingView = LayoutInflater.from(this).inflate(R.layout.floating_camera_mini, null)
        
        // 设置小窗点击事件
        miniFloatingView?.setOnClickListener {
            switchToFullView()
        }
        
        // 设置小窗拖拽
        setupMiniDragListener()
    }
    
    /**
     * 切换到小窗模式
     */
    private fun switchToMiniView() {
        try {
            // 移除完整悬浮窗
            floatingView?.let { view ->
                windowManager.removeView(view)
            }
            windowParams?.apply {
                x = x + (floatingView?.width?:0)
                y = y + (floatingView?.height?:0)
            }
            // 添加小窗
            floatingView = miniFloatingView
            isMinimized = true
            
            // 更新小窗应用图标
            val miniIcon = miniFloatingView?.findViewById<ImageView>(R.id.ivMiniAppIcon)
            val appInfo = MyAppsManager.getInstance().getInstalledTargetAppInfo(targetPackageName, targetUserId)
            appInfo?.let { info ->
                miniIcon?.setImageDrawable(info.getAppIcon(this))
            }

            windowManager.addView(floatingView, windowParams)
            Log.d(TAG, "切换到小窗模式")
        } catch (e: Exception) {
            Log.e(TAG, "切换到小窗模式失败", e)
        }
    }
    
    /**
     * 切换到完整悬浮窗模式
     */
    private fun switchToFullView() {
        try {
            // 移除小窗
            floatingView?.let { view ->
                windowManager.removeView(view)
            }
            
            // 添加完整悬浮窗
            floatingView = fullFloatingView
            isMinimized = false
            val viewWidth = fullFloatingView?.width?:0
            val viewHeight = fullFloatingView?.height?:0
            windowParams?.apply {
                x = x - viewWidth
                y = y - viewHeight
            }
            windowManager.addView(floatingView, windowParams)
            Log.d(TAG, "切换到完整悬浮窗模式")
        } catch (e: Exception) {
            Log.e(TAG, "切换到完整悬浮窗模式失败", e)
        }
    }
    
    /**
     * 设置小窗拖拽监听
     */
    private fun setupMiniDragListener() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        
        miniFloatingView?.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    windowParams?.let { params ->
                        initialX = params.x
                        initialY = params.y
                    }
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    windowParams?.let { params ->
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        
                        try {
                            windowManager.updateViewLayout(floatingView, params)
                        } catch (e: Exception) {
                            Log.e(TAG, "更新小窗位置失败", e)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    // 检查是否是点击事件（移动距离很小）
                    val deltaX = kotlin.math.abs(event.rawX - initialTouchX)
                    val deltaY = kotlin.math.abs(event.rawY - initialTouchY)
                    if (deltaX < 10 && deltaY < 10) {
                        view.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }
    
    private fun initViews() {
        floatingView?.let { view ->
            ivAppIcon = view.findViewById(R.id.ivAppIcon)
            tvAppName = view.findViewById(R.id.tvAppName)
            tvVideoName = view.findViewById(R.id.tvVideoName)
            tvVideoInfo = view.findViewById(R.id.tvVideoInfo)
            switchAudio = view.findViewById(R.id.switchAudio)
            switchVideoProtection = view.findViewById(R.id.switch_video_protection)
            btnChangeVideo = view.findViewById(R.id.btnChangeVideo)
            btnToggleWindow = view.findViewById(R.id.btnToggleWindow)
            btnClose = view.findViewById(R.id.btnClose)
        }
    }
    
    private fun setupClickListeners() {
        // 关闭按钮
        btnClose.setOnClickListener {
            stopSelf()
        }

        // 视频保护开关
        switchVideoProtection.setOnCheckedChangeListener { _, isChecked ->
            handleVideoProtectionToggle(isChecked)
        }

        // 声音开关
        switchAudio.setOnCheckedChangeListener { _, isChecked ->
            val intent = Intent(FakeCameraVideoActivity.ACTION_TOGGLE_AUDIO).apply {
                putExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME, targetPackageName)
                putExtra(FakeCameraVideoActivity.EXTRA_USER_ID, targetUserId)
            }
            sendBroadcast(intent)
        }
        
        // 更换视频按钮
        btnChangeVideo.setOnClickListener {
            val intent = Intent(FakeCameraVideoActivity.ACTION_CHANGE_VIDEO).apply {
                putExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME, targetPackageName)
                putExtra(FakeCameraVideoActivity.EXTRA_USER_ID, targetUserId)
            }
            sendBroadcast(intent)
        }
        
        // 切换小窗按钮
        btnToggleWindow.setOnClickListener {
            switchToMiniView()
        }
    }
    
    private fun setupDragListener() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        
        floatingView?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    windowParams?.let { params ->
                        initialX = params.x
                        initialY = params.y
                    }
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    windowParams?.let { params ->
                        params.x = initialX + (event.rawX - initialTouchX).toInt()
                        params.y = initialY + (event.rawY - initialTouchY).toInt()
                        
                        try {
                            windowManager.updateViewLayout(floatingView, params)
                        } catch (e: Exception) {
                            Log.e(TAG, "更新悬浮窗位置失败", e)
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }
    
    private fun updateViewContent() {
        // 更新应用信息
        val appInfo = MyAppsManager.getInstance().getInstalledTargetAppInfo(targetPackageName, targetUserId)
        appInfo?.let { info ->
            tvAppName.text = info.getShowAppName(this)
            ivAppIcon.setImageDrawable(info.getAppIcon(this))
        }
        
        // 更新视频信息
        updateVideoInfo()
        
        // 更新音频状态（默认开启声音）
        updateAudioState()
        
        // 更新视频保护状态
        updateVideoProtectionState()
    }
    
    /**
     * 处理视频保护开关切换
     */
    private fun handleVideoProtectionToggle(isEnabled: Boolean) {
        if (isEnabled) {
            // 启用视频保护
            enableVideoProtection()
        } else {
            // 禁用视频保护
            disableVideoProtection()
        }
    }
    
    /**
     * 启用视频保护
     */
    private fun enableVideoProtection() {
        val intent = Intent("com.nuts.spacex.ENABLE_VIDEO_PROTECTION").apply {
            putExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME, targetPackageName)
            putExtra(FakeCameraVideoActivity.EXTRA_USER_ID, targetUserId)
        }
        sendBroadcast(intent)
        Log.d(TAG, "发送启用视频保护广播: $targetPackageName, $targetUserId")
        
        // 通知FakeCameraVideoActivity更新状态显示
        val updateIntent = Intent(FakeCameraVideoActivity.ACTION_UPDATE_PROTECTION_STATE).apply {
            putExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME, targetPackageName)
            putExtra(FakeCameraVideoActivity.EXTRA_USER_ID, targetUserId)
            putExtra("protection_enabled", true)
        }
        sendBroadcast(updateIntent)
        Log.d(TAG, "通知设置页更新视频保护状态为已启用")
    }
    
    /**
     * 禁用视频保护
     */
    private fun disableVideoProtection() {
        val intent = Intent("com.nuts.spacex.DISABLE_VIDEO_PROTECTION").apply {
            putExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME, targetPackageName)
            putExtra(FakeCameraVideoActivity.EXTRA_USER_ID, targetUserId)
        }
        sendBroadcast(intent)
        Log.d(TAG, "发送禁用视频保护广播: $targetPackageName, $targetUserId")
        
        // 通知FakeCameraVideoActivity更新状态显示
        val updateIntent = Intent(FakeCameraVideoActivity.ACTION_UPDATE_PROTECTION_STATE).apply {
            putExtra(FakeCameraVideoActivity.EXTRA_PACKAGE_NAME, targetPackageName)
            putExtra(FakeCameraVideoActivity.EXTRA_USER_ID, targetUserId)
            putExtra("protection_enabled", false)
        }
        sendBroadcast(updateIntent)
        
        // 关闭悬浮窗
        stopSelf()
        Log.d(TAG, "视频保护已禁用，关闭悬浮窗并通知设置页更新状态")
    }
    
    /**
     * 更新视频保护状态
     */
    private fun updateVideoProtectionState() {
        val isVideoSet = FakeCameraVideoActivity.isFakeCameraVideoFileSet(this, targetPackageName, targetUserId)
        switchVideoProtection.isChecked = isVideoSet
        Log.d(TAG, "视频保护状态: ${if (isVideoSet) "已启用" else "已禁用"}")
    }
    
    private fun updateVideoInfo() {
        val videoInfo = getStoredVideoInfo()
        val key = "${targetPackageName}_${targetUserId}"
        Log.d(TAG, "尝试获取视频信息，key: $key")
        
        if (videoInfo != null) {
            tvVideoName.text = videoInfo.name
            tvVideoInfo.text = formatVideoInfo(videoInfo)
            Log.d(TAG, "成功获取视频信息: ${videoInfo.name}, 文件大小: ${videoInfo.fileSize}, 分辨率: ${videoInfo.width}x${videoInfo.height}")
        } else {
            tvVideoName.text = "未设置视频"
            tvVideoInfo.text = "请选择摄像头视频"
            Log.d(TAG, "未找到视频信息，检查SharedPreferences文件: video_info_prefs, key: $key")
        }
    }
    
    private fun updateAudioState() {
        val audioPrefs = getSharedPreferences("camera_video_audio", Context.MODE_PRIVATE)
        val key = "${targetPackageName}_${targetUserId}_audio"
        val isMuted = audioPrefs.getBoolean(key, false) // 默认false表示不静音，即开启声音
        switchAudio.isChecked = !isMuted // Switch显示的是"开启声音"状态，默认为true
    }
    
    private fun getStoredVideoInfo(): FakeCameraVideoActivity.VideoInfo? {
        val prefs = getSharedPreferences("video_info_prefs", Context.MODE_PRIVATE)
        val key = "${targetPackageName}_${targetUserId}"
        
        val name = prefs.getString("${key}_name", null) ?: return null
        
        return FakeCameraVideoActivity.VideoInfo(
            name = name,
            duration = prefs.getLong("${key}_duration", 0L),
            bitrate = prefs.getLong("${key}_bitrate", 0L),
            width = prefs.getInt("${key}_width", 0),
            height = prefs.getInt("${key}_height", 0),
            path = prefs.getString("${key}_path", "") ?: "",
            fileSize = prefs.getLong("${key}_fileSize", 0L)
        )
    }
    
    private fun formatVideoInfo(videoInfo: FakeCameraVideoActivity.VideoInfo): String {
        val duration = formatDuration(videoInfo.duration)
        val bitrate = "${videoInfo.bitrate / 1000}kbps"
        val resolution = "${videoInfo.width}x${videoInfo.height}"
        return "$duration  $bitrate  $resolution"
    }
    
    private fun formatDuration(duration: Long): String {
        val seconds = duration / 1000
        val minutes = seconds / 60
        val hours = minutes / 60
        return when {
            hours > 0 -> String.format("%d:%02d:%02d", hours, minutes % 60, seconds % 60)
            else -> String.format("%d:%02d", minutes, seconds % 60)
        }
    }
    
    /**
     * 初始化Hook状态 - 跨进程问题，暂时注释
     */
    private fun initializeHookState() {
        // 由于VideoHookManager运行在子进程中，直接调用会有跨进程问题
        // 这里仅从SharedPreferences读取状态
        Log.d(TAG, "初始化音频状态从SharedPreferences")
    }
    
    /**
     * 同步音频状态（从Hook层到UI）- 跨进程问题，暂时注释
     */
    private fun syncAudioStateFromHook() {
        // 由于VideoHookManager运行在子进程中，直接调用会有跨进程问题
        // 音频状态同步通过广播机制处理
        Log.d(TAG, "音频状态同步通过广播机制处理")
    }
}