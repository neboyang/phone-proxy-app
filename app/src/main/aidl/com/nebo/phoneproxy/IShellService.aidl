package com.nebo.phoneproxy;

// 运行在 Shizuku 拉起的 shell(uid 2000) 进程里，只用来执行切换飞行模式的固定命令。
interface IShellService {
    // Shizuku 约定的保留事务号：解绑时由 Shizuku 调用，进程自行退出
    void destroy() = 16777114;

    // 返回 "退出码\n输出"
    String exec(String command) = 1;
}
