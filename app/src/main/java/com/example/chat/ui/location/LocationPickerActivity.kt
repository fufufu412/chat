package com.example.chat.ui.location

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.CameraPosition
import com.amap.api.maps.model.CircleOptions
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.services.core.LatLonPoint
import com.amap.api.services.geocoder.GeocodeResult
import com.amap.api.services.geocoder.GeocodeSearch
import com.amap.api.services.geocoder.RegeocodeQuery
import com.amap.api.services.geocoder.RegeocodeResult
import com.amap.api.services.poisearch.PoiResult
import com.amap.api.services.poisearch.PoiSearch
import com.example.chat.R
import com.example.chat.databinding.ActivityLocationPickerBinding
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.location.LocationManager
import com.example.chat.infra.scheduler.model.TriggerConfig
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 位置选择器界面
 * 使用高德地图让用户选择触发位置
 *
 * 返回结果：
 * - latitude: 纬度
 * - longitude: 经度
 * - radiusMeters: 半径（米）
 * - enter: 进入时触发
 * - exit: 离开时触发
 * - name: 位置名称
 */
@AndroidEntryPoint
class LocationPickerActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "LocationPicker"

        // Intent Extra Keys
        const val EXTRA_LATITUDE = "latitude"
        const val EXTRA_LONGITUDE = "longitude"
        const val EXTRA_RADIUS = "radius"
        const val EXTRA_ENTER = "enter"
        const val EXTRA_EXIT = "exit"
        const val EXTRA_NAME = "name"

        // 默认值
        const val DEFAULT_RADIUS = 100f
        const val MIN_RADIUS = 50f
        const val MAX_RADIUS = 1000f

        // 默认位置（北京）作为最后的兜底
        private val DEFAULT_LOCATION = LatLng(39.9042, 116.4074)

        /**
         * 从 Intent 结果创建 GeofenceConfig
         */
        fun createGeofenceConfigFromResult(data: Intent?): TriggerConfig.GeofenceConfig? {
            if (data == null) return null

            val latitude = data.getDoubleExtra(EXTRA_LATITUDE, 0.0)
            val longitude = data.getDoubleExtra(EXTRA_LONGITUDE, 0.0)

            if (latitude == 0.0 && longitude == 0.0) return null

            return TriggerConfig.GeofenceConfig(
                latitude = latitude,
                longitude = longitude,
                radiusMeters = data.getFloatExtra(EXTRA_RADIUS, DEFAULT_RADIUS),
                enter = data.getBooleanExtra(EXTRA_ENTER, true),
                exit = data.getBooleanExtra(EXTRA_EXIT, false),
                name = data.getStringExtra(EXTRA_NAME)
            )
        }
    }

    @Inject
    lateinit var locationCache: LocationCache

    @Inject
    lateinit var locationManager: LocationManager

    private lateinit var binding: ActivityLocationPickerBinding
    private var aMap: AMap? = null
    private lateinit var geocodeSearch: GeocodeSearch

    private var selectedLatLng: LatLng? = null
    private var selectedRadius: Float = DEFAULT_RADIUS
    private var triggerEnter: Boolean = true
    private var triggerExit: Boolean = false

    // 标记是否已移动到初始位置
    private var hasMovedToInitialPosition = false

    // 用户当前位置（用于显示蓝点）
    private var userLocation: LatLng? = null

    // 搜索结果适配器
    private lateinit var searchResultsAdapter: PoiSearchResultsAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLocationPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupMapView(savedInstanceState)
        setupSearchResultsList()
        setupSearch()
        setupRadiusControl()
        setupTriggerTypeSelector()
        setupButtons()

        // 如果有传入已有配置，加载它
        loadExistingConfig()
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            finish()
        }
    }

    private fun setupSearchResultsList() {
        searchResultsAdapter = PoiSearchResultsAdapter()
        binding.recyclerSearchResults.layoutManager = LinearLayoutManager(this)
        binding.recyclerSearchResults.adapter = searchResultsAdapter

        searchResultsAdapter.onItemClick = { poiItem ->
            // 点击搜索结果，移动地图到该位置
            val latLng = LatLng(poiItem.latLonPoint.latitude, poiItem.latLonPoint.longitude)
            moveCameraTo(latLng)
            updateLocationName(poiItem.title ?: "已选择位置")
            hideSearchResults()
            selectedLatLng = latLng
            updateMapCircle()
        }

        // 关闭按钮
        binding.btnCloseSearchResults.setOnClickListener {
            hideSearchResults()
        }
    }

    private fun showSearchResults(results: List<com.amap.api.services.core.PoiItem>) {
        binding.searchResultsCard.visibility = View.VISIBLE
        searchResultsAdapter.setData(results, userLocation)
    }

    private fun hideSearchResults() {
        binding.searchResultsCard.visibility = View.GONE
    }

    private fun setupMapView(savedInstanceState: Bundle?) {
        binding.mapView.onCreate(savedInstanceState)

        // Lite版本SDK使用异步方式获取地图对象
        binding.mapView.getMapAsyn { map ->
            aMap = map

            // 设置地图交互监听
            aMap?.setOnCameraChangeListener(object : AMap.OnCameraChangeListener {
                override fun onCameraChange(position: CameraPosition?) {
                    // 相机移动中
                }

                override fun onCameraChangeFinish(position: CameraPosition?) {
                    position?.target?.let {
                        onMapPositionChanged(it)
                    }
                }
            })

            // 移动到初始位置
            moveToInitialPosition()
        }

        // 初始化地理编码搜索
        geocodeSearch = GeocodeSearch(this)
        geocodeSearch.setOnGeocodeSearchListener(object : GeocodeSearch.OnGeocodeSearchListener {
            override fun onRegeocodeSearched(result: RegeocodeResult?, rCode: Int) {
                if (rCode == 1000 && result != null) {
                    val address = result.regeocodeAddress
                    val name = address?.formatAddress ?: "未知位置"
                    updateLocationName(name)
                }
            }

            override fun onGeocodeSearched(result: GeocodeResult?, rCode: Int) {
                // 正向地理编码搜索结果（用于搜索功能）
                if (rCode == 1000 && result != null && result.geocodeAddressList?.isNotEmpty() == true) {
                    val firstResult = result.geocodeAddressList[0]
                    val latLng = LatLng(firstResult.latLonPoint.latitude, firstResult.latLonPoint.longitude)
                    moveCameraTo(latLng)
                }
            }
        })
    }

    /**
     * 移动到初始位置
     * 优先级：已有配置 > 缓存位置 > 实时定位 > 默认位置（北京）
     */
    private fun moveToInitialPosition() {
        // 1. 检查是否有传入的已有配置
        val intentLatitude = intent.getDoubleExtra(EXTRA_LATITUDE, 0.0)
        val intentLongitude = intent.getDoubleExtra(EXTRA_LONGITUDE, 0.0)

        if (intentLatitude != 0.0 && intentLongitude != 0.0) {
            Log.d(TAG, "Using intent location: $intentLatitude, $intentLongitude")
            selectedLatLng = LatLng(intentLatitude, intentLongitude)
            aMap?.moveCamera(CameraUpdateFactory.newLatLngZoom(selectedLatLng!!, 16f))
            updateMapCircle()
            hasMovedToInitialPosition = true
            // 同时获取用户当前位置显示蓝点
            fetchUserLocation()
            return
        }

        // 2. 检查缓存位置
        val cachedLocation = locationCache.getCachedLocation()
        if (cachedLocation != null && locationCache.isCacheValid()) {
            Log.d(TAG, "Using cached location: ${cachedLocation.latitude}, ${cachedLocation.longitude}")
            selectedLatLng = LatLng(cachedLocation.latitude, cachedLocation.longitude)
            // 保存用户当前位置用于显示蓝点
            userLocation = selectedLatLng
            aMap?.moveCamera(CameraUpdateFactory.newLatLngZoom(selectedLatLng!!, 15f))
            updateMapCircle()
            hasMovedToInitialPosition = true
            // 显示缓存的位置名称
            if (!cachedLocation.address.isNullOrBlank()) {
                updateLocationName(cachedLocation.address)
            }
            return
        }

        // 3. 缓存失效或不存在，尝试实时定位
        Log.d(TAG, "Cache invalid or empty, trying to get current location")
        lifecycleScope.launch {
            try {
                val location = locationManager.getCurrentLocation(timeoutMs = 10000)
                if (location != null && !hasMovedToInitialPosition) {
                    Log.d(TAG, "Got current location: ${location.latitude}, ${location.longitude}")
                    selectedLatLng = LatLng(location.latitude, location.longitude)
                    // 保存用户当前位置用于显示蓝点
                    userLocation = selectedLatLng
                    aMap?.moveCamera(CameraUpdateFactory.newLatLngZoom(selectedLatLng!!, 15f))
                    updateMapCircle()
                    hasMovedToInitialPosition = true
                    // 显示定位到的地址
                    val address = locationManager.getAddressDescription(location)
                    updateLocationName(address)
                } else if (!hasMovedToInitialPosition) {
                    // 4. 定位失败，使用默认位置
                    Log.w(TAG, "Failed to get location, using default location (Beijing)")
                    aMap?.moveCamera(CameraUpdateFactory.newLatLngZoom(DEFAULT_LOCATION, 15f))
                    hasMovedToInitialPosition = true
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error getting location: ${e.message}")
                if (!hasMovedToInitialPosition) {
                    // 定位异常，使用默认位置
                    aMap?.moveCamera(CameraUpdateFactory.newLatLngZoom(DEFAULT_LOCATION, 15f))
                    hasMovedToInitialPosition = true
                }
            }
        }
    }

    /**
     * 获取用户当前位置（用于显示蓝点，不影响地图中心）
     */
    private fun fetchUserLocation() {
        lifecycleScope.launch {
            try {
                val location = locationManager.getCurrentLocation(timeoutMs = 5000)
                if (location != null) {
                    userLocation = LatLng(location.latitude, location.longitude)
                    updateMapCircle()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to get user location for blue dot: ${e.message}")
            }
        }
    }

    private fun onMapPositionChanged(latLng: LatLng) {
        selectedLatLng = latLng

        // 更新坐标显示
        binding.textCoordinates.text = String.format("%.6f, %.6f", latLng.latitude, latLng.longitude)

        // 逆地理编码获取位置名称
        val query = RegeocodeQuery(
            LatLonPoint(latLng.latitude, latLng.longitude),
            200f,
            GeocodeSearch.AMAP
        )
        geocodeSearch.getFromLocationAsyn(query)

        // 更新地图上的圆圈
        updateMapCircle()
    }

    private fun updateLocationName(name: String) {
        binding.textLocationName.text = name
    }

    private fun updateMapCircle() {
        val latLng = selectedLatLng ?: return
        val map = aMap ?: return

        map.clear()

        // 添加触发区域圆圈（透明填充，只显示边框）
        val circleOptions = CircleOptions()
            .center(latLng)
            .radius(selectedRadius.toDouble())
            .strokeColor(getColor(R.color.primary))
            .strokeWidth(4f)
            .fillColor(android.graphics.Color.TRANSPARENT)  // 透明填充
        map.addCircle(circleOptions)

        // 添加中心点标记
        val markerOptions = MarkerOptions()
            .position(latLng)
            .anchor(0.5f, 0.5f)
        map.addMarker(markerOptions)

        // 添加用户当前位置蓝点（如果有，只显示标记不带圆圈）
        userLocation?.let { userPos ->
            // 蓝点标记（不带精度圈）
            val blueMarkerOptions = MarkerOptions()
                .position(userPos)
                .anchor(0.5f, 0.5f)
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE))
            map.addMarker(blueMarkerOptions)
        }
    }

    private fun setupSearch() {
        // 设置搜索按钮点击事件
        binding.editSearch.setOnEditorActionListener { _, actionId, _ ->
            Log.d(TAG, "Editor action: $actionId, expected: ${EditorInfo.IME_ACTION_SEARCH}")
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                val keyword = binding.editSearch.text?.toString()?.trim()
                Log.d(TAG, "Search keyword: $keyword")
                if (!keyword.isNullOrBlank()) {
                    searchLocation(keyword)
                } else {
                    Toast.makeText(this, "请输入搜索内容", Toast.LENGTH_SHORT).show()
                }
                true
            } else {
                false
            }
        }

        // 添加文本变化监听，显示/隐藏清除按钮
        binding.editSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                binding.btnClearSearch.visibility = if (s?.isNotEmpty() == true) View.VISIBLE else View.GONE
            }
        })

        binding.btnClearSearch.setOnClickListener {
            binding.editSearch.text?.clear()
        }
    }

    private fun searchLocation(keyword: String) {
        Log.d(TAG, "Starting POI search for: $keyword")

        // 隐藏软键盘
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(binding.editSearch.windowToken, 0)

        // 使用高德POI搜索
        try {
            val query = PoiSearch.Query(keyword, "", "")
            query.pageSize = 20
            query.pageNum = 0

            val poiSearch = PoiSearch(this@LocationPickerActivity, query)
            poiSearch.setOnPoiSearchListener(object : PoiSearch.OnPoiSearchListener {
                override fun onPoiSearched(result: PoiResult?, rCode: Int) {
                    Log.d(TAG, "POI search result: rCode=$rCode, pois=${result?.pois?.size ?: 0}")
                    runOnUiThread {
                        if (rCode == 1000 && result != null && result.pois?.isNotEmpty() == true) {
                            showSearchResults(result.pois!!)
                        } else {
                            val msg = if (rCode != 1000) "搜索错误: $rCode" else "未找到相关地点"
                            Toast.makeText(this@LocationPickerActivity, msg, Toast.LENGTH_SHORT).show()
                            hideSearchResults()
                        }
                    }
                }

                override fun onPoiItemSearched(poiItem: com.amap.api.services.core.PoiItem?, rCode: Int) {
                    // 单个POI详情搜索，暂不处理
                }
            })
            poiSearch.searchPOIAsyn()
        } catch (e: Exception) {
            Log.e(TAG, "Search failed: ${e.message}", e)
            Toast.makeText(this@LocationPickerActivity, "搜索失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun moveCameraTo(latLng: LatLng) {
        aMap?.animateCamera(CameraUpdateFactory.newLatLngZoom(latLng, 16f))
    }

    private fun setupRadiusControl() {
        // SeekBar: 50m - 1000m, progress = radius - 50
        binding.seekBarRadius.progress = (selectedRadius - MIN_RADIUS).toInt()

        binding.seekBarRadius.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                selectedRadius = progress + MIN_RADIUS
                binding.textRadius.text = "${selectedRadius.toInt()}m"
                updateMapCircle()
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {}
        })

        updateRadiusDisplay()
    }

    private fun updateRadiusDisplay() {
        binding.textRadius.text = "${selectedRadius.toInt()}m"
    }

    private fun setupTriggerTypeSelector() {
        binding.chipGroupTriggerType.setOnCheckedStateChangeListener { _, checkedIds ->
            triggerEnter = checkedIds.contains(R.id.chipEnter) || checkedIds.contains(R.id.chipBoth)
            triggerExit = checkedIds.contains(R.id.chipExit) || checkedIds.contains(R.id.chipBoth)
        }
    }

    private fun setupButtons() {
        binding.btnSave.setOnClickListener {
            saveAndFinish()
        }
    }

    private fun loadExistingConfig() {
        val latitude = intent.getDoubleExtra(EXTRA_LATITUDE, 0.0)
        val longitude = intent.getDoubleExtra(EXTRA_LONGITUDE, 0.0)
        val radius = intent.getFloatExtra(EXTRA_RADIUS, DEFAULT_RADIUS)
        val enter = intent.getBooleanExtra(EXTRA_ENTER, true)
        val exit = intent.getBooleanExtra(EXTRA_EXIT, false)
        val name = intent.getStringExtra(EXTRA_NAME)

        if (latitude != 0.0 && longitude != 0.0) {
            selectedLatLng = LatLng(latitude, longitude)
            selectedRadius = radius
            triggerEnter = enter
            triggerExit = exit

            // 更新UI
            binding.seekBarRadius.progress = (radius - MIN_RADIUS).toInt()
            updateRadiusDisplay()

            // 设置触发类型
            when {
                enter && exit -> binding.chipBoth.isChecked = true
                exit -> binding.chipExit.isChecked = true
                else -> binding.chipEnter.isChecked = true
            }

            // 更新名称
            if (!name.isNullOrBlank()) {
                binding.textLocationName.text = name
            }
            // 地图移动已在 moveToInitialPosition 中处理
        }
    }

    private fun saveAndFinish() {
        val latLng = selectedLatLng
        if (latLng == null) {
            Toast.makeText(this, "请先选择位置", Toast.LENGTH_SHORT).show()
            return
        }

        val name = binding.textLocationName.text?.toString() ?: "已选择位置"

        val result = Intent().apply {
            putExtra(EXTRA_LATITUDE, latLng.latitude)
            putExtra(EXTRA_LONGITUDE, latLng.longitude)
            putExtra(EXTRA_RADIUS, selectedRadius)
            putExtra(EXTRA_ENTER, triggerEnter)
            putExtra(EXTRA_EXIT, triggerExit)
            putExtra(EXTRA_NAME, name)
        }

        setResult(RESULT_OK, result)
        finish()
    }

    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()
    }

    override fun onPause() {
        super.onPause()
        binding.mapView.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.mapView.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        binding.mapView.onDestroy()
        locationManager.stopLocation()
    }

    /**
     * 计算两点之间的距离（米）
     */
    private fun calculateDistance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val earthRadius = 6371000.0 // 地球半径（米）
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2).pow(2)
        val c = 2 * asin(sqrt(a))
        return earthRadius * c
    }
}

/**
 * POI 搜索结果适配器
 * 支持分页，每页显示6条，支持前后翻页
 */
class PoiSearchResultsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val PAGE_SIZE = 6
        private const val VIEW_TYPE_ITEM = 0
        private const val VIEW_TYPE_FOOTER = 1

        fun calculateDistanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val earthRadius = 6371000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val a = kotlin.math.sin(dLat / 2).pow(2) +
                kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
                kotlin.math.sin(dLng / 2).pow(2)
            val c = 2 * kotlin.math.asin(kotlin.math.sqrt(a))
            return earthRadius * c
        }
    }

    private var allItems: List<com.amap.api.services.core.PoiItem> = emptyList()
    private var userLocation: LatLng? = null
    private var currentPage = 0

    var onItemClick: ((com.amap.api.services.core.PoiItem) -> Unit)? = null

    private val totalPages: Int
        get() = if (allItems.isEmpty()) 0 else (allItems.size + PAGE_SIZE - 1) / PAGE_SIZE

    private val pageStartIndex: Int
        get() = currentPage * PAGE_SIZE

    private val pageEndIndex: Int
        get() = minOf((currentPage + 1) * PAGE_SIZE, allItems.size)

    fun setData(newItems: List<com.amap.api.services.core.PoiItem>, userLoc: LatLng?) {
        userLocation = userLoc
        currentPage = 0
        // 按距离排序
        allItems = if (userLoc != null) {
            newItems.sortedBy { item ->
                calculateDistanceMeters(
                    userLoc.latitude, userLoc.longitude,
                    item.latLonPoint.latitude, item.latLonPoint.longitude
                )
            }
        } else {
            newItems
        }
        notifyDataSetChanged()
    }

    fun nextPage() {
        if (currentPage < totalPages - 1) {
            currentPage++
            notifyDataSetChanged()
        }
    }

    fun prevPage() {
        if (currentPage > 0) {
            currentPage--
            notifyDataSetChanged()
        }
    }

    override fun getItemViewType(position: Int): Int {
        return if (position < PAGE_SIZE) {
            VIEW_TYPE_ITEM
        } else {
            VIEW_TYPE_FOOTER
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == VIEW_TYPE_ITEM) {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_poi_search_result, parent, false)
            ViewHolder(view)
        } else {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_pagination_footer, parent, false)
            FooterViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is ViewHolder) {
            val actualIndex = pageStartIndex + position
            val item = if (actualIndex < allItems.size) allItems[actualIndex] else null
            holder.bind(item, userLocation)
            if (item != null) {
                holder.itemView.setOnClickListener {
                    onItemClick?.invoke(item)
                }
            }
        } else if (holder is FooterViewHolder) {
            holder.bind(currentPage + 1, totalPages,
                hasPrev = currentPage > 0,
                hasNext = currentPage < totalPages - 1,
                onPrev = { prevPage() },
                onNext = { nextPage() }
            )
        }
    }

    override fun getItemCount(): Int {
        // 固定返回 PAGE_SIZE + 1（footer），确保容器大小不变
        return if (allItems.isEmpty()) 0 else PAGE_SIZE + 1
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val textTitle: TextView = view.findViewById(R.id.textPoiTitle)
        private val textAddress: TextView = view.findViewById(R.id.textPoiAddress)
        private val textDistance: TextView = view.findViewById(R.id.textPoiDistance)

        fun bind(item: com.amap.api.services.core.PoiItem?, userLoc: LatLng?) {
            if (item == null) {
                // 空占位：显示空白
                textTitle.text = ""
                textAddress.text = ""
                textDistance.text = ""
                itemView.setOnClickListener(null)
                itemView.isEnabled = false
            } else {
                textTitle.text = item.title
                textAddress.text = item.snippet ?: ""
                itemView.isEnabled = true

                if (userLoc != null) {
                    val distance = calculateDistanceMeters(
                        userLoc.latitude, userLoc.longitude,
                        item.latLonPoint.latitude, item.latLonPoint.longitude
                    )
                    textDistance.text = if (distance < 1000) {
                        "${distance.toInt()}m"
                    } else {
                        String.format("%.1fkm", distance / 1000)
                    }
                } else {
                    textDistance.text = ""
                }
            }
        }
    }

    class FooterViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val btnPrev: android.widget.ImageButton = view.findViewById(R.id.btnPrevPage)
        private val btnNext: android.widget.ImageButton = view.findViewById(R.id.btnNextPage)
        private val textPageInfo: TextView = view.findViewById(R.id.textPageInfo)

        fun bind(currentPage: Int, totalPages: Int, hasPrev: Boolean, hasNext: Boolean, onPrev: () -> Unit, onNext: () -> Unit) {
            textPageInfo.text = "$currentPage / $totalPages"

            btnPrev.isEnabled = hasPrev
            btnPrev.alpha = if (hasPrev) 1f else 0.3f
            btnPrev.setOnClickListener { if (hasPrev) onPrev() }

            btnNext.isEnabled = hasNext
            btnNext.alpha = if (hasNext) 1f else 0.3f
            btnNext.setOnClickListener { if (hasNext) onNext() }
        }
    }
}