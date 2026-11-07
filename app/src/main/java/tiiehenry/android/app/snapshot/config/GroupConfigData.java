package tiiehenry.android.app.snapshot.config;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * 分组数据配置类
 * 保存在 group.json 文件中
 */
public class GroupConfigData {
    // 用户 ID
    public int userId = 0;

    // 分组名称
    public String name;

    // 排序配置
    public SortConfig sortConfig = new SortConfig();

    // 锁定列表，保存不允许删除的应用包名
    public List<String> lockedList = new ArrayList<>();

    /**
     * 成员模式：exclusive（默认）| shared。缺省或未知按 exclusive。
     */
    public String membershipMode = "exclusive";

    /**
     * 从 JSON 字符串解析配置（静态工厂方法）
     */
    public static GroupConfigData fromJson(String jsonString) {
        GroupConfigData data = JSON.parseObject(jsonString, GroupConfigData.class);
        if (data == null) {
            return new GroupConfigData();
        }
        if (data.lockedList == null) {
            data.lockedList = new ArrayList<>();
        }
        if (data.sortConfig == null) {
            data.sortConfig = new SortConfig();
        }
        if (data.sortConfig.sortOrder == null) {
            data.sortConfig.sortOrder = new ArrayList<>();
        }
        return data;
    }

    /**
     * 将配置转换为 JSON 字符串
     */
    public String toJson() {
        return JSON.toJSONString(this, JSONWriter.Feature.PrettyFormat);
    }
}
